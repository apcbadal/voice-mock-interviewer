package com.apcbadal.interviewer.profile;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import com.apcbadal.interviewer.domain.Category;
import com.apcbadal.interviewer.domain.Role;

class StackCatalogTest {

    @Test
    void matchesAliases() {
        assertEquals("react", StackCatalog.match("ReactJS").orElseThrow().slug());
        assertEquals("kubernetes", StackCatalog.match("k8s").orElseThrow().slug());
        assertEquals("csharp", StackCatalog.match("C#").orElseThrow().slug());
        assertEquals("spring-boot", StackCatalog.match("Spring Boot").orElseThrow().slug());
        assertTrue(StackCatalog.match("SvelteKit").isEmpty());
    }

    @Test
    void slugifiesUnknownNames() {
        assertEquals("apache-flink", StackCatalog.slugify("Apache Flink"));
        assertEquals("dotnet-maui", StackCatalog.slugify(".NET MAUI"));
    }

    @Test
    void categoryAliases() {
        assertEquals(Category.SYSTEM_DESIGN, Category.fromSlug("HLD").orElseThrow());
        assertEquals(Category.ALGORITHMS, Category.fromSlug("dsa").orElseThrow());
        assertEquals(Category.PRODUCT, Category.fromSlug("pm").orElseThrow());
        assertEquals(Category.SYSTEM_DESIGN, Category.fromSlug("system design").orElseThrow());
    }

    @Test
    void everyOnboardingOptionIsInTheCatalog() {
        for (Role role : Role.values()) {
            for (OnboardingFlow.Step step : OnboardingFlow.steps(role)) {
                if (!step.isLevel()) {
                    step.options().forEach(o -> assertTrue(StackCatalog.bySlug(o).isPresent(), o));
                }
            }
        }
    }
}
