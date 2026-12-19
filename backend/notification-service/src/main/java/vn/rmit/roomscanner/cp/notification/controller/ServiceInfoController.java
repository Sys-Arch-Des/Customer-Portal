package vn.rmit.roomscanner.cp.notification.controller;

import java.util.Map;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/** Smoke endpoint used to check gateway routing and discovery. Remove once real endpoints exist. */
@RestController
public class ServiceInfoController {

    @Value("${spring.application.name}")
    private String name;

    @Value("${eureka.instance.instance-id:${spring.application.name}}")
    private String instance;

    @GetMapping("/internal/info")
    public Map<String, String> info() {
        return Map.of("service", name, "instance", instance);
    }
}
