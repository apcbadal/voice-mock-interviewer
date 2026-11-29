package com.apcbadal.interviewer.profile;

import java.util.List;
import java.util.Map;

import com.apcbadal.interviewer.domain.Category;
import com.apcbadal.interviewer.domain.Role;

/** The questions asked during /setup, per role. Each answer becomes a primary stack item. */
public final class OnboardingFlow {

    public static final String LEVEL_KEY = "level";
    public static final List<String> LEVELS = List.of("0-2", "3-5", "5-8", "8+");

    /**
     * @param key      short id used in button callback data
     * @param prompt   question shown to the user
     * @param category where the answer goes (null for the level step)
     * @param options  catalog slugs offered as buttons
     */
    public record Step(String key, String prompt, Category category, List<String> options) {
        public boolean isLevel() {
            return LEVEL_KEY.equals(key);
        }
    }

    private static final Step FRONTEND = new Step("fe", "Frontend framework?", Category.TECH_STACK,
            List.of("react", "angular", "vue", "nextjs"));
    private static final Step BACKEND = new Step("be", "Backend framework?", Category.TECH_STACK,
            List.of("spring-boot", "nodejs", "dotnet", "django"));
    private static final Step LANGUAGE = new Step("lang", "Main programming language?", Category.LANGUAGE,
            List.of("java", "typescript", "python", "go", "csharp"));
    private static final Step FE_LANGUAGE = new Step("lang", "Main language?", Category.LANGUAGE,
            List.of("typescript", "javascript"));
    private static final Step OPS_LANGUAGE = new Step("lang", "Scripting / main language?", Category.LANGUAGE,
            List.of("python", "go", "java"));
    private static final Step DATABASE = new Step("db", "Main database?", Category.DATABASE,
            List.of("postgresql", "mysql", "mongodb", "dynamodb"));
    private static final Step CLOUD = new Step("cloud", "Cloud platform?", Category.CLOUD_DEVOPS,
            List.of("aws", "azure", "gcp"));
    private static final Step OPS_TOOLS = new Step("ops", "Main DevOps tool?", Category.CLOUD_DEVOPS,
            List.of("kubernetes", "docker", "terraform", "ci-cd"));
    private static final Step LEVEL = new Step(LEVEL_KEY, "Years of experience?", null, LEVELS);

    private static final Map<Role, List<Step>> STEPS = Map.of(
            Role.FULL_STACK, List.of(FRONTEND, BACKEND, LANGUAGE, CLOUD, LEVEL),
            Role.BACKEND, List.of(BACKEND, LANGUAGE, DATABASE, CLOUD, LEVEL),
            Role.FRONTEND, List.of(FRONTEND, FE_LANGUAGE, LEVEL),
            Role.DEVOPS, List.of(CLOUD, OPS_TOOLS, OPS_LANGUAGE, LEVEL),
            Role.PRODUCT, List.of(LEVEL));

    private OnboardingFlow() {
    }

    public static List<Step> steps(Role role) {
        return STEPS.get(role);
    }
}
