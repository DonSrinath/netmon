package sg.netmon;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.scheduling.annotation.EnableScheduling;

import java.security.Security;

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
