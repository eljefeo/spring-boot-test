package com.example.docservice;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.boot.web.servlet.support.SpringBootServletInitializer;

/**
 * merge-service.war: accepts merge requests into its own MERGE_REQUEST table and runs the merge
 * worker. Its own schema only; no NAS and no file service tables: documents are checked, read and stored
 * through the file service API via Apigee (see FileApiClient).
 */
@SpringBootApplication
@ConfigurationPropertiesScan
public class MergeServiceApplication extends SpringBootServletInitializer {

    @Override
    protected SpringApplicationBuilder configure(SpringApplicationBuilder builder) {
        return builder.sources(MergeServiceApplication.class);
    }

    public static void main(String[] args) {
        SpringApplication.run(MergeServiceApplication.class, args);
    }
}
