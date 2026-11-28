package sg.netmon;

import org.springframework.stereotype.Service;

import java.io.ByteArrayOutputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadLocalRandom;

@Service
public class DnsResolverService {

    public record ResolverResult(String resolver, String domain, Double ms, boolean ok, String error) {}

    public record ComparisonReport(String domain, List<ResolverResult> results, String fastestResolver) {}

    private final NetmonProperties props;

    public DnsResolverService(NetmonProperties props) {
        this.props = props;
    }

    private static final java.util.regex.Pattern VALID_DOMAIN =
            java.util.regex.Pattern.compile("^[a-zA-Z0-9](?:[a-zA-Z0-9.-]{0,251}[a-zA-Z0-9])?$");

    static boolean isValidDomain(String domain) {
        if (domain == null || !VALID_DOMAIN.matcher(domain).matches()) return false;
        for (String label : domain.split("\\.", -1)) {
            if (label.isEmpty() || label.length() > 63 || label.startsWith("-") || label.endsWith("-")) {
                return false;
            }
        }
        return true;
    }

    public ComparisonReport compare(String domain) {
        String targetDomain = (domain == null || domain.isBlank()) ? "google.com" : domain.trim();
        if (!isValidDomain(targetDomain)) {
            return new ComparisonReport(
                    targetDomain,
                    List.of(new ResolverResult("validation", targetDomain, null, false, "invalid domain name")),
                    null
            );
        }
        List<String> resolvers = new ArrayList<>();
        resolvers.add("system");
        resolvers.addAll(props.getDnsResolvers());

        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            List<CompletableFuture<ResolverResult>> futures = resolvers.stream()
                    .map(r -> CompletableFuture.supplyAsync(() -> query(r, targetDomain), pool))
                    .toList();
            List<ResolverResult> results = futures.stream().map(CompletableFuture::join).toList();
            String fastest = results.stream()
                    .filter(r -> r.ok() && r.ms() != null)
                    .min(Comparator.comparingDouble(ResolverResult::ms))
                    .map(ResolverResult::resolver)
                    .orElse(null);
            return new ComparisonReport(targetDomain, results, fastest);
        }
    }

    public ResolverResult query(String resolver, String domain) {
        if ("system".equalsIgnoreCase(resolver)) {
            long t0 = System.nanoTime();
            try {
                InetAddress.getByName(domain);
                return new ResolverResult("system", domain, (System.nanoTime() - t0) / 1_000_000.0, true, null);
            } catch (Exception e) {
                return new ResolverResult("system", domain, null, false, e.getMessage());
            }
        }
        return queryUdp(resolver, 53, domain, 2500);
    }

    /** Sends a direct RFC 1035 UDP DNS A-record query to the specified resolver IP. */
    public ResolverResult queryUdp(String resolverIp, int port, String domain, int timeoutMs) {
        int txId = ThreadLocalRandom.current().nextInt(1, 65535);
        byte[] packet = buildDnsQuery(domain, txId);
        long t0 = System.nanoTime();
        try (DatagramSocket socket = new DatagramSocket()) {
            socket.setSoTimeout(timeoutMs);
            InetAddress addr = InetAddress.getByName(resolverIp);
            socket.send(new DatagramPacket(packet, packet.length, addr, port));

            byte[] buf = new byte[512];
            DatagramPacket resp = new DatagramPacket(buf, buf.length);
            socket.receive(resp);
            double ms = (System.nanoTime() - t0) / 1_000_000.0;

            if (resp.getLength() < 12) {
                return new ResolverResult(resolverIp, domain, ms, false, "short DNS response");
            }
            int respId = ((buf[0] & 0xFF) << 8) | (buf[1] & 0xFF);
            int rcode = buf[3] & 0x0F;
            if (respId != txId) {
                return new ResolverResult(resolverIp, domain, ms, false, "transaction ID mismatch");
            }
            if (rcode != 0) {
                return new ResolverResult(resolverIp, domain, ms, false, "DNS RCODE=" + rcode);
            }
            return new ResolverResult(resolverIp, domain, ms, true, null);
        } catch (Exception e) {
            return new ResolverResult(resolverIp, domain, null, false, e.getMessage());
        }
    }

    static byte[] buildDnsQuery(String domain, int txId) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        // Header (12 bytes): ID, Flags (RD=1 -> 0x0100), QDCOUNT=1, AN/NS/AR=0
        out.write((txId >> 8) & 0xFF);
        out.write(txId & 0xFF);
        out.write(0x01);
        out.write(0x00);
        out.write(0x00);
        out.write(0x01);
        for (int i = 0; i < 6; i++) out.write(0x00);

        // QNAME
        for (String label : domain.split("\\.")) {
            if (label.isEmpty()) continue;
            byte[] bytes = label.getBytes(StandardCharsets.US_ASCII);
            out.write(bytes.length & 0xFF);
            out.write(bytes, 0, bytes.length);
        }
        out.write(0x00); // root terminator
        // QTYPE = A (1), QCLASS = IN (1)
        out.write(0x00);
        out.write(0x01);
        out.write(0x00);
        out.write(0x01);
        return out.toByteArray();
    }
}

