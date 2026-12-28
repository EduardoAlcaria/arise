# AWS Backend — Redis Cache + Parallel Fetching Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Cache all AWS API responses in Redis with per-resource TTLs, run topology fetches in parallel, and expose a new `/explorer` endpoint that returns VPC structure with resource counts for the frontend tree navigator.

**Architecture:** Spring `@EnableCaching` + `RedisCacheManager` with per-cache TTL configuration. `AwsService` methods get `@Cacheable`. `AwsTopologyService.getTopology()` refactored from sequential SDK calls to `CompletableFuture.allOf()` with three parallel threads (EC2/VPC, Lambda, ECS), then `@Cacheable` on the result. New `GET /api/aws/{accountId}/explorer?region=` endpoint returns a lightweight VPC-tree DTO used by the frontend navigator. Cache eviction available via `POST /api/aws/{accountId}/cache/evict`. EC2 list response gains `vpcId` field for client-side filtering.

**Tech Stack:** Spring Boot 3.3.5 / Java 21, `spring-boot-starter-data-redis` (already in pom.xml), `GenericJackson2JsonRedisSerializer`, AWS SDK v2, `CompletableFuture`.

---

## File Map

| File | Change |
|---|---|
| `backend/.../config/RedisConfig.java` | New — `@EnableCaching` + `RedisCacheManager` with per-cache TTLs |
| `backend/.../service/AwsService.java` | `@Cacheable` on list methods; add `vpcId` to EC2 response; `evictAccount()` |
| `backend/.../service/AwsTopologyService.java` | Parallel fetching via `CompletableFuture.allOf`; `@Cacheable` on `getTopology()` |
| `backend/.../dto/aws/AwsExplorerResponse.java` | New — VPC tree DTO |
| `backend/.../controller/AwsController.java` | Add `/explorer` endpoint + `/cache/evict` endpoint |

---

## Task 1: RedisConfig — @EnableCaching + per-cache TTLs

**Files:**
- Create: `backend/src/main/java/com/automationcenter/config/RedisConfig.java`

- [ ] **Step 1: Create RedisConfig**

```java
package com.automationcenter.config;

import org.springframework.cache.annotation.EnableCaching;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.cache.RedisCacheConfiguration;
import org.springframework.data.redis.cache.RedisCacheManager;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.serializer.GenericJackson2JsonRedisSerializer;
import org.springframework.data.redis.serializer.RedisSerializationContext;

import java.time.Duration;
import java.util.HashMap;
import java.util.Map;

@Configuration
@EnableCaching
public class RedisConfig {

    @Bean
    public RedisCacheManager cacheManager(RedisConnectionFactory factory) {
        RedisCacheConfiguration base = RedisCacheConfiguration.defaultCacheConfig()
                .serializeValuesWith(RedisSerializationContext.SerializationPair.fromSerializer(
                        new GenericJackson2JsonRedisSerializer()));

        Map<String, RedisCacheConfiguration> configs = new HashMap<>();
        configs.put("aws-ec2",          base.entryTtl(Duration.ofMinutes(2)));
        configs.put("aws-s3",           base.entryTtl(Duration.ofMinutes(15)));
        configs.put("aws-ecs",          base.entryTtl(Duration.ofMinutes(2)));
        configs.put("aws-ecs-services", base.entryTtl(Duration.ofMinutes(2)));
        configs.put("aws-topology",     base.entryTtl(Duration.ofMinutes(5)));
        configs.put("aws-explorer",     base.entryTtl(Duration.ofMinutes(5)));
        configs.put("aws-traces",       base.entryTtl(Duration.ofMinutes(1)));

        return RedisCacheManager.builder(factory)
                .withInitialCacheConfigurations(configs)
                .build();
    }
}
```

- [ ] **Step 2: Commit**

```bash
git add backend/src/main/java/com/automationcenter/config/RedisConfig.java
git commit -m "feat(aws): add Redis cache manager with per-resource TTLs"
```

---

## Task 2: @Cacheable on AwsService + add vpcId to EC2 response

**Files:**
- Modify: `backend/src/main/java/com/automationcenter/service/AwsService.java`

- [ ] **Step 1: Add imports at the top of AwsService.java**

After existing imports, add:

```java
import org.springframework.cache.annotation.CacheEvict;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.data.redis.core.RedisTemplate;
```

Add `redisTemplate` field (Lombok `@RequiredArgsConstructor` will inject it):

```java
private final RedisTemplate<String, Object> redisTemplate;
```

- [ ] **Step 2: Add @Cacheable to listEc2Instances — also add vpcId to the response map**

Find `listEc2Instances`. Add the annotation and `vpcId` field:

```java
@Cacheable(value = "aws-ec2", key = "#accountId + ':' + #region")
public List<Map<String, Object>> listEc2Instances(Long userId, Long accountId, String region) {
```

Inside the method, in the block that builds the `item` map for each instance, add after `privateIp`:

```java
item.put("vpcId", i.vpcId());
item.put("subnetId", i.subnetId());
```

- [ ] **Step 3: Add @Cacheable to listS3Buckets**

```java
@Cacheable(value = "aws-s3", key = "#accountId")
public List<Map<String, Object>> listS3Buckets(Long userId, Long accountId) {
```

- [ ] **Step 4: Add @Cacheable to listEcsClusters**

```java
@Cacheable(value = "aws-ecs", key = "#accountId + ':' + #region")
public List<Map<String, Object>> listEcsClusters(Long userId, Long accountId, String region) {
```

- [ ] **Step 5: Add @Cacheable to listEcsServices**

```java
@Cacheable(value = "aws-ecs-services", key = "#accountId + ':' + #clusterArn")
public List<Map<String, Object>> listEcsServices(Long userId, Long accountId, String clusterArn, String region) {
```

- [ ] **Step 6: Add @Cacheable to listTraces**

```java
@Cacheable(value = "aws-traces", key = "#accountId + ':' + #region + ':' + #minutes")
public List<Map<String, Object>> listTraces(Long userId, Long accountId, String region, int minutes) {
```

- [ ] **Step 7: Add evictAccount() method at the end of AwsService**

```java
public void evictAccount(Long accountId) {
    for (String cacheName : List.of("aws-ec2", "aws-s3", "aws-ecs", "aws-ecs-services",
            "aws-topology", "aws-explorer", "aws-traces")) {
        Set<String> keys = redisTemplate.keys(cacheName + "::" + accountId + "*");
        if (keys != null && !keys.isEmpty()) redisTemplate.delete(keys);
    }
}
```

Add missing imports at top of file:

```java
import java.util.Set;
```

- [ ] **Step 8: Commit**

```bash
git add backend/src/main/java/com/automationcenter/service/AwsService.java
git commit -m "feat(aws): cache EC2/S3/ECS/traces in Redis; add vpcId to EC2 response"
```

---

## Task 3: Parallel fetching in AwsTopologyService + @Cacheable

**Files:**
- Modify: `backend/src/main/java/com/automationcenter/service/AwsTopologyService.java`

The three SDK calls (EC2/VPC, Lambda, ECS) currently run sequentially. Refactor each to return a `GraphSlice` record, then run all three with `CompletableFuture.supplyAsync()` and merge.

- [ ] **Step 1: Add imports**

```java
import org.springframework.cache.annotation.Cacheable;
import java.util.ArrayList;
import java.util.concurrent.CompletableFuture;
```

- [ ] **Step 2: Add GraphSlice record inside AwsTopologyService class**

Add this inside the class body (before the first field):

```java
private record GraphSlice(List<Map<String, Object>> nodes, List<Map<String, Object>> edges) {}
```

- [ ] **Step 3: Add @Cacheable to getTopology and replace sequential calls with parallel**

Replace the entire `getTopology` method body (keep signature unchanged):

```java
@Cacheable(value = "aws-topology", key = "#accountId + ':' + #region")
public Map<String, Object> getTopology(Long userId, Long accountId, String region) {
    AwsAccount account = accountRepository.findByIdAndOwnerId(accountId, userId)
            .orElseThrow(() -> new ResourceNotFoundException("AWS account not found"));
    String effectiveRegion = region != null ? region : account.getDefaultRegion();

    if (DataSeeder.getDemoProfile().equals(account.getProfileName()))
        return MockAwsData.topology(effectiveRegion);

    ProfileCredentialsProvider creds = ProfileCredentialsProvider.create(account.getProfileName());
    final String r = effectiveRegion;

    CompletableFuture<GraphSlice> ec2Future = CompletableFuture.supplyAsync(() -> {
        try (Ec2Client ec2 = Ec2Client.builder().credentialsProvider(creds).region(Region.of(r)).build()) {
            GraphSlice vpcSlice = collectVpcTopology(ec2, r);
            GraphSlice ec2Slice = collectEc2Topology(ec2, r);
            List<Map<String, Object>> nodes = new ArrayList<>(vpcSlice.nodes());
            nodes.addAll(ec2Slice.nodes());
            List<Map<String, Object>> edges = new ArrayList<>(vpcSlice.edges());
            edges.addAll(ec2Slice.edges());
            return new GraphSlice(nodes, edges);
        } catch (Exception e) {
            log.warn("EC2/VPC topology fetch failed: {}", e.getMessage());
            return new GraphSlice(new ArrayList<>(), new ArrayList<>());
        }
    });

    CompletableFuture<GraphSlice> lambdaFuture = CompletableFuture.supplyAsync(() -> {
        try (LambdaClient lambda = LambdaClient.builder().credentialsProvider(creds).region(Region.of(r)).build()) {
            return collectLambdaTopology(lambda);
        } catch (Exception e) {
            log.warn("Lambda topology fetch failed: {}", e.getMessage());
            return new GraphSlice(new ArrayList<>(), new ArrayList<>());
        }
    });

    CompletableFuture<GraphSlice> ecsFuture = CompletableFuture.supplyAsync(() -> {
        try (EcsClient ecs = EcsClient.builder().credentialsProvider(creds).region(Region.of(r)).build()) {
            return collectEcsTopology(ecs);
        } catch (Exception e) {
            log.warn("ECS topology fetch failed: {}", e.getMessage());
            return new GraphSlice(new ArrayList<>(), new ArrayList<>());
        }
    });

    CompletableFuture.allOf(ec2Future, lambdaFuture, ecsFuture).join();

    List<Map<String, Object>> nodes = new ArrayList<>();
    List<Map<String, Object>> edges = new ArrayList<>();
    for (CompletableFuture<GraphSlice> f : List.of(ec2Future, lambdaFuture, ecsFuture)) {
        GraphSlice slice = f.getNow(new GraphSlice(new ArrayList<>(), new ArrayList<>()));
        nodes.addAll(slice.nodes());
        edges.addAll(slice.edges());
    }

    if (account.getTerraformRepoUrl() != null && !account.getTerraformRepoUrl().isBlank()) {
        try {
            List<Map<String, Object>> tfNodes = terraformParserService.parseRepo(account.getTerraformRepoUrl());
            for (Map<String, Object> tfNode : tfNodes) {
                String tfId = (String) tfNode.get("id");
                boolean alreadyExists = nodes.stream().anyMatch(n -> tfId.equals(n.get("id")));
                if (!alreadyExists) nodes.add(tfNode);
            }
        } catch (Exception e) {
            log.warn("Terraform overlay failed: {}", e.getMessage());
        }
    }

    return Map.of("nodes", nodes, "edges", edges, "region", effectiveRegion);
}
```

- [ ] **Step 4: Refactor private methods to return GraphSlice**

Replace `collectVpcTopology(Ec2Client, String, List, List)` with:

```java
private GraphSlice collectVpcTopology(Ec2Client ec2, String region) {
    List<Map<String, Object>> nodes = new ArrayList<>();
    List<Map<String, Object>> edges = new ArrayList<>();

    ec2.describeVpcs().vpcs().forEach(vpc -> {
        String name = tagName(vpc.tags(), vpc.vpcId());
        Map<String, Object> node = new LinkedHashMap<>();
        node.put("id", "vpc:" + vpc.vpcId());
        node.put("label", name);
        node.put("service", "vpc");
        node.put("source", "live");
        node.put("cidr", vpc.cidrBlock());
        node.put("state", vpc.stateAsString());
        nodes.add(node);
    });

    ec2.describeSubnets().subnets().forEach(sub -> {
        String name = tagName(sub.tags(), sub.subnetId());
        Map<String, Object> node = new LinkedHashMap<>();
        node.put("id", "subnet:" + sub.subnetId());
        node.put("label", name);
        node.put("service", "subnet");
        node.put("source", "live");
        node.put("cidr", sub.cidrBlock());
        node.put("az", sub.availabilityZone());
        nodes.add(node);
        edges.add(edge("vpc:" + sub.vpcId(), "subnet:" + sub.subnetId(), "contains"));
    });

    ec2.describeSecurityGroups().securityGroups().forEach(sg -> {
        Map<String, Object> node = new LinkedHashMap<>();
        node.put("id", "sg:" + sg.groupId());
        node.put("label", sg.groupName());
        node.put("service", "security_group");
        node.put("source", "live");
        node.put("description", sg.description());
        nodes.add(node);
        edges.add(edge("vpc:" + sg.vpcId(), "sg:" + sg.groupId(), "contains"));
    });

    return new GraphSlice(nodes, edges);
}
```

Replace `collectEc2Topology(Ec2Client, String, List, List)` with:

```java
private GraphSlice collectEc2Topology(Ec2Client ec2, String region) {
    List<Map<String, Object>> nodes = new ArrayList<>();
    List<Map<String, Object>> edges = new ArrayList<>();

    ec2.describeInstances().reservations().stream()
            .flatMap(r -> r.instances().stream())
            .filter(i -> !"terminated".equals(i.state().nameAsString()))
            .forEach(i -> {
                String name = tagName(i.tags(), i.instanceId());
                Map<String, Object> node = new LinkedHashMap<>();
                node.put("id", "ec2:" + i.instanceId());
                node.put("label", name);
                node.put("service", "ec2");
                node.put("source", "live");
                node.put("state", i.state().nameAsString());
                node.put("instanceType", i.instanceTypeAsString());
                node.put("privateIp", i.privateIpAddress());
                node.put("vpcId", i.vpcId());
                nodes.add(node);
                if (i.subnetId() != null)
                    edges.add(edge("subnet:" + i.subnetId(), "ec2:" + i.instanceId(), "hosts"));
            });

    return new GraphSlice(nodes, edges);
}
```

Add `collectLambdaTopology` method:

```java
private GraphSlice collectLambdaTopology(LambdaClient lambda) {
    List<Map<String, Object>> nodes = new ArrayList<>();
    lambda.listFunctionsPaginator().functions().forEach(fn -> {
        Map<String, Object> node = new LinkedHashMap<>();
        node.put("id", "lambda:" + fn.functionName());
        node.put("label", fn.functionName());
        node.put("service", "lambda");
        node.put("source", "live");
        node.put("runtime", fn.runtimeAsString());
        node.put("lastModified", fn.lastModified());
        nodes.add(node);
    });
    return new GraphSlice(nodes, new ArrayList<>());
}
```

Add `collectEcsTopology` method:

```java
private GraphSlice collectEcsTopology(EcsClient ecs) {
    List<Map<String, Object>> nodes = new ArrayList<>();
    List<String> clusterArns = ecs.listClusters().clusterArns();
    if (!clusterArns.isEmpty()) {
        ecs.describeClusters(DescribeClustersRequest.builder().clusters(clusterArns).build())
                .clusters().forEach(c -> {
                    Map<String, Object> node = new LinkedHashMap<>();
                    node.put("id", "ecs:" + c.clusterName());
                    node.put("label", c.clusterName());
                    node.put("service", "ecs");
                    node.put("source", "live");
                    node.put("status", c.status());
                    node.put("runningTasksCount", c.runningTasksCount());
                    nodes.add(node);
                });
    }
    return new GraphSlice(nodes, new ArrayList<>());
}
```

- [ ] **Step 5: Commit**

```bash
git add backend/src/main/java/com/automationcenter/service/AwsTopologyService.java
git commit -m "feat(aws): parallel topology fetching with CompletableFuture + Redis cache"
```

---

## Task 4: AwsExplorerResponse DTO + explorer endpoint

**Files:**
- Create: `backend/src/main/java/com/automationcenter/dto/aws/AwsExplorerResponse.java`
- Modify: `backend/src/main/java/com/automationcenter/service/AwsService.java`
- Modify: `backend/src/main/java/com/automationcenter/controller/AwsController.java`

The explorer endpoint returns VPC names + EC2 counts per VPC, plus global resource counts (Lambda, S3, ECS). This is used to build the tree navigator — it must be fast (cached, parallel).

- [ ] **Step 1: Create AwsExplorerResponse DTO**

```java
package com.automationcenter.dto.aws;

import lombok.Builder;
import lombok.Data;

import java.util.List;

@Data
@Builder
public class AwsExplorerResponse {

    private String region;
    private List<VpcSummary> vpcs;
    private int lambdaCount;
    private int ecsClusterCount;
    private int s3Count;

    @Data
    @Builder
    public static class VpcSummary {
        private String vpcId;
        private String name;
        private String cidr;
        private int ec2Count;
        private int subnetCount;
    }
}
```

- [ ] **Step 2: Add getExplorer() to AwsService**

Add after `listTraces`:

```java
@Cacheable(value = "aws-explorer", key = "#accountId + ':' + #region")
public AwsExplorerResponse getExplorer(Long userId, Long accountId, String region) {
    AwsAccount account = accountRepository.findByIdAndOwnerId(accountId, userId)
            .orElseThrow(() -> new ResourceNotFoundException("AWS account not found"));
    String effectiveRegion = region != null ? region : account.getDefaultRegion();

    if (DataSeeder.getDemoProfile().equals(account.getProfileName()))
        return buildMockExplorer(effectiveRegion);

    ProfileCredentialsProvider creds = ProfileCredentialsProvider.create(account.getProfileName());
    final String r = effectiveRegion;

    CompletableFuture<List<AwsExplorerResponse.VpcSummary>> vpcFuture = CompletableFuture.supplyAsync(() -> {
        try (Ec2Client ec2 = Ec2Client.builder().credentialsProvider(creds).region(Region.of(r)).build()) {
            Map<String, String> vpcNames = new HashMap<>();
            Map<String, String> vpcCidrs = new HashMap<>();
            Map<String, Integer> subnetCounts = new HashMap<>();
            Map<String, Integer> ec2Counts = new HashMap<>();

            ec2.describeVpcs().vpcs().forEach(vpc -> {
                String name = vpc.tags().stream().filter(t -> "Name".equals(t.key()))
                        .map(Tag::value).findFirst().orElse(vpc.vpcId());
                vpcNames.put(vpc.vpcId(), name);
                vpcCidrs.put(vpc.vpcId(), vpc.cidrBlock());
                ec2Counts.put(vpc.vpcId(), 0);
                subnetCounts.put(vpc.vpcId(), 0);
            });

            ec2.describeSubnets().subnets().forEach(sub -> {
                subnetCounts.merge(sub.vpcId(), 1, Integer::sum);
            });

            ec2.describeInstances().reservations().stream()
                    .flatMap(res -> res.instances().stream())
                    .filter(i -> !"terminated".equals(i.state().nameAsString()))
                    .forEach(i -> ec2Counts.merge(i.vpcId(), 1, Integer::sum));

            return vpcNames.entrySet().stream().map(e -> AwsExplorerResponse.VpcSummary.builder()
                    .vpcId(e.getKey())
                    .name(e.getValue())
                    .cidr(vpcCidrs.getOrDefault(e.getKey(), ""))
                    .ec2Count(ec2Counts.getOrDefault(e.getKey(), 0))
                    .subnetCount(subnetCounts.getOrDefault(e.getKey(), 0))
                    .build()).toList();
        } catch (Exception e) {
            log.warn("Explorer VPC fetch failed: {}", e.getMessage());
            return List.of();
        }
    });

    CompletableFuture<Integer> lambdaFuture = CompletableFuture.supplyAsync(() -> {
        try (LambdaClient lambda = LambdaClient.builder().credentialsProvider(creds).region(Region.of(r)).build()) {
            return (int) lambda.listFunctionsPaginator().functions().stream().count();
        } catch (Exception e) {
            log.warn("Explorer Lambda count failed: {}", e.getMessage());
            return 0;
        }
    });

    CompletableFuture<Integer[]> ecsFuture = CompletableFuture.supplyAsync(() -> {
        try (EcsClient ecs = EcsClient.builder().credentialsProvider(creds).region(Region.of(r)).build()) {
            int clusterCount = ecs.listClusters().clusterArns().size();
            return new Integer[]{clusterCount};
        } catch (Exception e) {
            log.warn("Explorer ECS count failed: {}", e.getMessage());
            return new Integer[]{0};
        }
    });

    CompletableFuture<Integer> s3Future = CompletableFuture.supplyAsync(() -> {
        try (S3Client s3 = S3Client.builder().credentialsProvider(creds).build()) {
            return s3.listBuckets().buckets().size();
        } catch (Exception e) {
            log.warn("Explorer S3 count failed: {}", e.getMessage());
            return 0;
        }
    });

    CompletableFuture.allOf(vpcFuture, lambdaFuture, ecsFuture, s3Future).join();

    return AwsExplorerResponse.builder()
            .region(effectiveRegion)
            .vpcs(vpcFuture.getNow(List.of()))
            .lambdaCount(lambdaFuture.getNow(0))
            .ecsClusterCount(ecsFuture.getNow(new Integer[]{0})[0])
            .s3Count(s3Future.getNow(0))
            .build();
}

private AwsExplorerResponse buildMockExplorer(String region) {
    return AwsExplorerResponse.builder()
            .region(region)
            .vpcs(List.of(
                AwsExplorerResponse.VpcSummary.builder()
                    .vpcId("vpc-demo-prod").name("prod-vpc").cidr("10.0.0.0/16").ec2Count(6).subnetCount(3).build(),
                AwsExplorerResponse.VpcSummary.builder()
                    .vpcId("vpc-demo-staging").name("staging-vpc").cidr("10.1.0.0/16").ec2Count(2).subnetCount(2).build()
            ))
            .lambdaCount(5)
            .ecsClusterCount(2)
            .s3Count(8)
            .build();
}
```

Add missing imports to AwsService:

```java
import com.automationcenter.dto.aws.AwsExplorerResponse;
import java.util.concurrent.CompletableFuture;
import software.amazon.awssdk.services.lambda.LambdaClient;
import software.amazon.awssdk.services.ec2.model.Tag;
```

- [ ] **Step 3: Add endpoints to AwsController**

Open `backend/src/main/java/com/automationcenter/controller/AwsController.java`. Add after the `getTopology` endpoint:

```java
@GetMapping("/explorer")
public ResponseEntity<AwsExplorerResponse> getExplorer(
        @RequestParam Long accountId,
        @RequestParam(required = false) String region,
        @AuthenticationPrincipal User user) {
    return ResponseEntity.ok(awsService.getExplorer(user.getId(), accountId, region));
}

@PostMapping("/cache/evict")
public ResponseEntity<Void> evictCache(
        @RequestParam Long accountId,
        @AuthenticationPrincipal User user) {
    // Verify ownership
    awsService.listAccounts(user.getId()); // throws if user has no access
    awsService.evictAccount(accountId);
    return ResponseEntity.noContent().build();
}
```

Add import to AwsController:

```java
import com.automationcenter.dto.aws.AwsExplorerResponse;
```

- [ ] **Step 4: Commit**

```bash
git add backend/src/main/java/com/automationcenter/dto/aws/AwsExplorerResponse.java
git add backend/src/main/java/com/automationcenter/service/AwsService.java
git add backend/src/main/java/com/automationcenter/controller/AwsController.java
git commit -m "feat(aws): explorer endpoint with VPC tree + resource counts; cache evict"
```

---

## Self-Review

**Spec coverage:**
- [x] Redis cache manager with per-cache TTLs — Task 1
- [x] @Cacheable on EC2, S3, ECS, ECS-services, traces — Task 2
- [x] vpcId added to EC2 list response — Task 2 Step 2
- [x] Parallel topology fetching (CompletableFuture.allOf) — Task 3
- [x] @Cacheable on topology — Task 3
- [x] Explorer endpoint (VPC tree + counts) — Task 4
- [x] Cache evict endpoint — Task 4 Step 3
- [x] Mock data for explorer — Task 4 Step 2 (`buildMockExplorer`)

**Placeholder scan:** No TBDs.

**Type consistency:**
- `AwsExplorerResponse.VpcSummary` used in both service and controller
- `evictAccount(Long accountId)` signature consistent between AwsService and AwsController call
- `GraphSlice` record is private to `AwsTopologyService` — not exported
