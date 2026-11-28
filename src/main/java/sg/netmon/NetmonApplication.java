package sg.netmon;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.scheduling.annotation.EnableScheduling;

import java.security.Security;

/**
 * Entry point for netmon — self-hosted multi-layer network monitor.
 *
 * @author Srinath Gamage
 * @see <a href="https://github.com/DonSrinath/netmon">netmon on GitHub</a>
 */
@SpringBootApplication
@EnableScheduling
@EnableConfigurationProperties(NetmonProperties.class)
public class NetmonApplication {
    public static void main(String[] args) {
        // disable JVM DNS cache so DNS timings are real
        Security.setProperty("networkaddress.cache.ttl", "0");
        Security.setProperty("networkaddress.cache.negative.ttl", "0");
        SpringApplication.run(NetmonApplication.class, args);
    }
}
