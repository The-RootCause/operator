package com.platform.api.security;

import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

@Configuration
public class OrgAccessWebConfig implements WebMvcConfigurer {

    private final OrgAccess orgAccess;

    public OrgAccessWebConfig(OrgAccess orgAccess) {
        this.orgAccess = orgAccess;
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(new OrgAccessInterceptor(orgAccess)).addPathPatterns("/api/v1/**");
    }
}
