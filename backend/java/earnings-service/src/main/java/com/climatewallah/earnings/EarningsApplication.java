package com.climatewallah.earnings;

import com.climatewallah.platform.web.WebFoundation;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Import;

@SpringBootApplication
@Import(WebFoundation.class)
public class EarningsApplication {
    public static void main(String[] args) {
        SpringApplication.run(EarningsApplication.class, args);
    }
}
