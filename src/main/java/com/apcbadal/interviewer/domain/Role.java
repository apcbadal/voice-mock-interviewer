package com.apcbadal.interviewer.domain;

import java.util.EnumMap;
import java.util.Map;

/** Role presets: the default share of each category in a mixed interview (weights, not strict %). */
public enum Role {
    FULL_STACK("Full Stack", Map.of(
            Category.TECH_STACK, 35, Category.LANGUAGE, 20, Category.SYSTEM_DESIGN, 10,
            Category.ALGORITHMS, 10, Category.ARCHITECTURE, 5, Category.DATABASE, 5,
            Category.CLOUD_DEVOPS, 5, Category.BEHAVIORAL, 10)),
    BACKEND("Backend", Map.of(
            Category.TECH_STACK, 30, Category.LANGUAGE, 20, Category.DATABASE, 10,
            Category.SYSTEM_DESIGN, 15, Category.ALGORITHMS, 10, Category.ARCHITECTURE, 5,
            Category.BEHAVIORAL, 10)),
    FRONTEND("Frontend", Map.of(
            Category.TECH_STACK, 40, Category.LANGUAGE, 25, Category.LLD, 10,
            Category.ALGORITHMS, 10, Category.BEHAVIORAL, 15)),
    DEVOPS("DevOps / Cloud", Map.of(
            Category.CLOUD_DEVOPS, 50, Category.TECH_STACK, 10, Category.SYSTEM_DESIGN, 15,
            Category.LANGUAGE, 10, Category.BEHAVIORAL, 15)),
    PRODUCT("Product Manager", Map.of(
            Category.PRODUCT, 70, Category.BEHAVIORAL, 30));

    private final String label;
    private final Map<Category, Integer> mix;

    Role(String label, Map<Category, Integer> mix) {
        this.label = label;
        this.mix = new EnumMap<>(mix);
    }

    public String label() { return label; }
    public Map<Category, Integer> mix() { return mix; }
}
