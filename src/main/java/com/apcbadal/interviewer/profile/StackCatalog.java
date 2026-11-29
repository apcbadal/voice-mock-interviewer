package com.apcbadal.interviewer.profile;

import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

import com.apcbadal.interviewer.domain.Category;

/**
 * Known technologies with their aliases, so common answers ("reactjs", "k8s", "c#") map to one topic slug
 * without an LLM call. Anything not here is normalised by {@link TopicNormalizer}.
 */
public final class StackCatalog {

    public record Tech(String slug, String label, Category category) {
    }

    private static final Map<String, Tech> BY_SLUG = new HashMap<>();
    private static final Map<String, Tech> BY_ALIAS = new HashMap<>();

    static {
        // frameworks / libraries
        add("react", "React", Category.TECH_STACK, "reactjs", "react.js");
        add("angular", "Angular", Category.TECH_STACK, "angularjs", "angular.js");
        add("vue", "Vue", Category.TECH_STACK, "vuejs", "vue.js");
        add("nextjs", "Next.js", Category.TECH_STACK, "next.js", "next");
        add("spring-boot", "Spring Boot", Category.TECH_STACK, "spring", "springboot", "spring boot");
        add("nodejs", "Node.js", Category.TECH_STACK, "node", "node.js", "express", "expressjs");
        add("nestjs", "NestJS", Category.TECH_STACK, "nest", "nest.js");
        add("dotnet", ".NET", Category.TECH_STACK, ".net", "asp.net", "aspnet", "dotnet core", ".net core");
        add("django", "Django", Category.TECH_STACK);
        add("fastapi", "FastAPI", Category.TECH_STACK);
        add("kafka", "Kafka", Category.TECH_STACK, "apache kafka");
        add("graphql", "GraphQL", Category.TECH_STACK);
        // languages
        add("java", "Java", Category.LANGUAGE);
        add("typescript", "TypeScript", Category.LANGUAGE, "ts");
        add("javascript", "JavaScript", Category.LANGUAGE, "js", "ecmascript");
        add("python", "Python", Category.LANGUAGE, "py");
        add("go", "Go", Category.LANGUAGE, "golang");
        add("csharp", "C#", Category.LANGUAGE, "c#", "c sharp");
        add("kotlin", "Kotlin", Category.LANGUAGE);
        add("cpp", "C++", Category.LANGUAGE, "c++");
        add("rust", "Rust", Category.LANGUAGE);
        // databases
        add("postgresql", "PostgreSQL", Category.DATABASE, "postgres", "psql");
        add("mysql", "MySQL", Category.DATABASE);
        add("mongodb", "MongoDB", Category.DATABASE, "mongo");
        add("redis", "Redis", Category.DATABASE);
        add("sql", "SQL", Category.DATABASE);
        add("dynamodb", "DynamoDB", Category.DATABASE, "dynamo");
        // cloud & devops
        add("aws", "AWS", Category.CLOUD_DEVOPS, "amazon web services");
        add("azure", "Azure", Category.CLOUD_DEVOPS, "microsoft azure");
        add("gcp", "GCP", Category.CLOUD_DEVOPS, "google cloud");
        add("kubernetes", "Kubernetes", Category.CLOUD_DEVOPS, "k8s", "eks", "aks", "gke");
        add("docker", "Docker", Category.CLOUD_DEVOPS, "containers");
        add("terraform", "Terraform", Category.CLOUD_DEVOPS, "iac");
        add("ci-cd", "CI/CD", Category.CLOUD_DEVOPS, "cicd", "ci/cd", "jenkins", "github actions", "gitlab ci");
    }

    private StackCatalog() {
    }

    private static void add(String slug, String label, Category category, String... aliases) {
        Tech t = new Tech(slug, label, category);
        BY_SLUG.put(slug, t);
        BY_ALIAS.put(slug, t);
        BY_ALIAS.put(label.toLowerCase(Locale.ROOT), t);
        for (String a : aliases) {
            BY_ALIAS.put(a.toLowerCase(Locale.ROOT), t);
        }
    }

    public static Optional<Tech> bySlug(String slug) {
        return Optional.ofNullable(BY_SLUG.get(slug));
    }

    public static Optional<Tech> match(String userText) {
        if (userText == null) {
            return Optional.empty();
        }
        String key = userText.trim().toLowerCase(Locale.ROOT);
        Tech t = BY_ALIAS.get(key);
        if (t == null) {
            t = BY_ALIAS.get(key.replace(' ', '-'));
        }
        return Optional.ofNullable(t);
    }

    /** Lower-case, hyphenated slug for anything typed. */
    public static String slugify(String text) {
        String s = text.trim().toLowerCase(Locale.ROOT)
                .replace("c#", "csharp").replace("c++", "cpp").replace(".net", "dotnet")
                .replaceAll("[^a-z0-9]+", "-")
                .replaceAll("(^-|-$)", "");
        return s.length() > 40 ? s.substring(0, 40) : s;
    }

    public static List<String> slugs(String... slugs) {
        return List.of(slugs);
    }
}
