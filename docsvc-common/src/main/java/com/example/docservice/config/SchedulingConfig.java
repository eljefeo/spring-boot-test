package com.example.docservice.config;

import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

/** Enables @Scheduled (the 5-minute runs of every PollingWorker) in both WARs. */
@Configuration
@EnableScheduling
public class SchedulingConfig {
}
