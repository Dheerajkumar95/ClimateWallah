package com.climatewallah.platform.web;

import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;

/** Explicit opt-in for servlet services. Domain packages stay independent. */
@Configuration(proxyBeanMethods = false)
@Import({RequestTraceFilter.class, ApiErrors.class})
public class WebFoundation {}
