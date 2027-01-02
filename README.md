# E-commerce microservices

Backend e-commerce découpé en microservices Spring Boot : catalogue produits, utilisateurs, panier et commandes, avec configuration centralisée, découverte de services, logs, métriques et traces distribuées.

## Architecture

```text
                         client (Postman, frontend)
                    (1) token │            │ (2) Authorization: Bearer <JWT>
                              ▼            ▼
                   ┌──────────────┐   ┌──────────────┐      ┌──────────────┐  ┌──────────────┐
                   │   Keycloak   │   │   gateway    │      │ config-server│  │    eureka    │
                   │    :8088     │   │    :8080     │      │    :8888     │  │    :8761     │
                   └──────────────┘   └──────┬───────┘      └──────────────┘  └──────────────┘
                                             │ lb:// (Eureka)   config au démarrage, enregistrement / découverte
              ┌──────────────────────────────┼──────────────────────────────┐
              ▼                              ▼                              ▼
       ┌─────────────┐                ┌─────────────┐                ┌─────────────┐
       │ product     │◄───────────────│ order       │───────────────►│ user        │
       │ :8081       │  HTTP (Eureka) │ :8083       │  HTTP (Eureka) │ :8082       │
       │ PostgreSQL  │                │ PostgreSQL  │                │ MongoDB     │
       └─────────────┘                └──────┬──────┘                └─────────────┘
                                             │ OrderCreatedEvent (Kafka, topic order.exchange.new)
                                             ▼
                                      ┌─────────────┐
                                      │ notification│
                                      │ :8086       │
                                      └─────────────┘
```

| Module | Nom applicatif | Port | Stockage | API |
|---|---|---|---|---|
| `config-server/` | `config-server` | 8888 | fichiers YAML (`config/`) | — |
| `eureka/` | `eureka` | 8761 | — | tableau de bord Eureka |
| `gateway/` | `gateway` | 8080 | — | point d'entrée : chemins courts (`/products`, `/users`, `/orders`, `/cart`) réécrits vers `/api/v1/...` des services |
| `product/` | `product-service` | 8081 | PostgreSQL (JPA + Flyway) | `/api/v1/products` |
| `user/` | `user-service` | 8082 | MongoDB | `/api/v1/users` |
| `order/` | `order-service` | 8083 | PostgreSQL (JPA + Flyway, schéma `order_service`) | `/api/v1/cart`, `/api/v1/orders` |
| `notification/` | `notification` | 8086 | — (consomme les événements de commande sur Kafka) | — |

Chaque module est un **projet Maven indépendant** avec son propre `mvnw` (pas de POM parent).

**Stack** : Java 21, Spring Boot 4.2.0, Spring Cloud 2026.0.0 (tous les modules ; Config, Bus/RabbitMQ, Netflix Eureka, LoadBalancer, Stream/Kafka, Function), Spring Security, Spring Data JPA / MongoDB, Flyway, springdoc-openapi, Micrometer (Prometheus + Tracing Brave/Zipkin), Lombok, Jackson 3, JUnit 5, Mockito, Testcontainers.

## Démarrage

### Prérequis
- JDK 21, Docker (obligatoire aussi pour les tests : Testcontainers).
- Les bases de données sont dans le cloud (PostgreSQL, MongoDB Atlas), configurées par les fichiers `.env` : les conteneurs PostgreSQL, pgAdmin, MongoDB et mongo-express du `docker-compose.yaml` sont **commentés**.

  | Avant | Après |
  |---|---|
  | conteneurs `postgres` (16, port 5432), `pgadmin` (5050), `mongo` (27017) et `mongo-express` dans le compose | services commentés ; `POSTGRES_*`, `DB_*` et `MONGODB_URI` pointent vers les bases cloud. Pour revenir en local : décommenter les services et remettre les URL `localhost` dans les `.env` |

### Variables d'environnement

| Service | Variables |
|---|---|
| order | `DB_URL` (défaut : PostgreSQL local, schéma `order_service`), `DB_USERNAME`, `DB_PASSWORD` |
| product | `POSTGRES_URL`, `POSTGRES_USERNAME`, `POSTGRES_PASSWORD`, RabbitMQ |
| user | `MONGODB_URI` (défaut : `mongodb://localhost:27017/user`), RabbitMQ, Keycloak : `KEYCLOAK_URL` (défaut `http://localhost:8088`), `KEYCLOAK_REALM` (défaut `ecom-app`), `KEYCLOAK_ADMIN_CLIENT_ID` (défaut `admin-cli`), `KEYCLOAK_ADMIN_USERNAME`, `KEYCLOAK_ADMIN_PASSWORD`, `KEYCLOAK_APP_CLIENT_UID` (UUID interne du client `oauth2-pkce`) |
| config-server | RabbitMQ |
| notification | — (Kafka en dur : `localhost:9092`, `kafka:29092` en profil `docker`) |

RabbitMQ = `RABBITMQ_HOST`, `RABBITMQ_PORT`, `RABBITMQ_USERNAME`, `RABBITMQ_PASSWORD`, `RABBITMQ_VIRTUAL_HOST` (défauts : broker local, `guest`).

Chaque module a un fichier **`.env`** (gitignoré, jamais commité) avec ses valeurs, par exemple les services cloud (PostgreSQL, MongoDB Atlas, CloudAMQP) pour se passer des conteneurs locaux. Il est chargé par Spring (`spring.config.import: optional:file:.env[.properties],optional:file:<module>/.env[.properties]` dans `application.yaml`) : le service peut être lancé depuis son dossier (`./mvnw spring-boot:run`) **ou depuis la racine du dépôt** (répertoire de travail par défaut dans IntelliJ, logs dans `logs/` lus par Alloy). Il n'est pas chargé en profil `test` : les tests restent sur Testcontainers et ne touchent jamais le cloud. Une variable d'environnement du système ou de la configuration de lancement IntelliJ est prioritaire sur le `.env`. Sur CloudAMQP, le vhost est égal au nom d'utilisateur (pas au nom du serveur).

### Ordre de lancement

Le `docker-compose.yaml` racine contient **tout** : l'infrastructure (RabbitMQ, Redis, Kafka, kafka-ui, Keycloak), l'observabilité (Loki, Alloy, Prometheus, Grafana, Zipkin) et les 7 applications (images `soffiane/<module>`, voir [Dockerisation des services](#dockerisation-des-services)). Il n'utilise pas de profils compose.

**Tout dans Docker** :
```bash
deploy/docker/build-images-jib.sh    # construit les 7 images (Git Bash)
docker compose up -d                 # infrastructure + observabilité + applications
```
Les applications attendent que config-server et eureka soient *healthy*. Seuls la gateway (8080), config-server (8888), eureka (8761), Keycloak (8088) et les outils sont exposés.

**Applications lancées depuis l'IDE ou Maven** : ne démarrer que l'infrastructure et l'observabilité, sinon les conteneurs des applications occupent les ports 8080, 8761 et 8888 :
```bash
docker compose up -d rabbitmq redis kafka kafka-ui keycloak read write backend loki-gateway alloy prometheus grafana zipkin

cd config-server && ./mvnw spring-boot:run   # 1. configuration
cd eureka        && ./mvnw spring-boot:run   # 2. registre de services
cd product       && ./mvnw spring-boot:run   # 3. puis les services, dans n'importe quel ordre
cd user          && ./mvnw spring-boot:run
cd order         && ./mvnw spring-boot:run
cd notification  && ./mvnw spring-boot:run   # consommateur des événements de commande
cd gateway       && ./mvnw spring-boot:run   # 4. facultatif : point d'entrée sur :8080
```

Sous Windows PowerShell : `.\mvnw.cmd`. Lancer les services depuis la racine du dépôt si l'on veut que leurs logs arrivent dans `logs/` (lu par Alloy).

### Configuration
- Les services ne contiennent que leur nom et `spring.config.import: optional:configserver:http://localhost:8888`. **La vraie configuration est dans `config-server/src/main/resources/config/<nom applicatif>.yml`** (`product-service.yml`, `gateway.yml`…), et dans `<nom applicatif>-docker.yml` pour le profil `docker`. eureka et notification gardent leur propre `application.yaml`.
- Le config-server tourne en profil `native` sur un chemin absolu : une modification des YAML est servie sans redémarrer le config-server (les services, eux, doivent être redémarrés ou rafraîchis via Spring Cloud Bus).
- `order-service` n'a besoin d'aucune préparation de base : Flyway crée le schéma `order_service` et applique `order/src/main/resources/db/migration` (`V1` tables panier/commandes, `V2` `user_id` en `varchar`).
- `product-service` aussi : Flyway applique `product/src/main/resources/db/migration` (`V1` table `products`) et Hibernate ne fait que valider (`ddl-auto: validate`). Une base déjà créée par l'ancien `ddl-auto: update` est marquée en version 1 au premier démarrage (`baseline-on-migrate`), sans être modifiée. Toute évolution du schéma passe par un nouveau fichier `V<n>__*.sql`.

  | Avant | Après |
  |---|---|
  | `ddl-auto: update` : Hibernate modifie la base tout seul, sans historique | Flyway (`V1__create_products_table.sql`) + `ddl-auto: validate` ; l'ancienne valeur reste en commentaire dans `product-service.yml` / `product-service-docker.yml` |

## API

Swagger UI sur chaque service : `http://localhost:<port>/swagger-ui.html` (spec : `/v3/api-docs`). **Swagger UI agrégé** sur la gateway : http://localhost:8080/swagger-ui.html, liste déroulante product / user / order (specs lues par les routes `/docs/<service>/v3/api-docs`, publiques). Lecture seule : le bouton *Try it out* vise l'adresse interne du service (`servers` de la spec) et les chemins `/api/v1/...`, non routés par la gateway ; pour appeler l'API, passer par `/products`, `/users`… avec un token.

### product-service (`/api/v1/products`)
| Méthode | Chemin | Description |
|---|---|---|
| GET | `/` | Produits actifs |
| POST | `/` | Créer un produit (`stock` à 0 par défaut) |
| GET | `/{id}` | Produit actif par id (404 si inexistant ou inactif) |
| PUT | `/{id}` | Remplacer un produit |
| DELETE | `/{id}` | Supprimer (suppression physique) |
| GET | `/search?name=` | Recherche par nom (actifs, en stock) ; 404 si aucun résultat |
| GET | `/simulate?simulate=true` | Endpoint de test : lève une exception (500) pour simuler une panne (retry, circuit breaker) ; `false` (défaut) répond « Product service is ok » |

### user-service (`/api/v1/users`)
| Méthode | Chemin | Description |
|---|---|---|
| GET | `/` | Liste des utilisateurs |
| POST | `/` | Créer un utilisateur (email unique) et son compte Keycloak |
| GET | `/{id}` | Utilisateur par id |
| PUT | `/{id}` | Remplacer un utilisateur (adresse comprise) |

**Rôle** (`role`, enum `UserRole`) : `ADMIN` ou `CUSTOMER` (par défaut `CUSTOMER`), sensible à la casse. Un rôle inconnu ou un JSON mal formé renvoie **400** « Malformed request body », et rien n'est enregistré.

**Création et Keycloak** : `POST` exige en plus `username` et `password` (400 sinon ; ignorés au `PUT`, jamais stockés dans MongoDB). Le compte est d'abord créé dans Keycloak avec le rôle client `USER` de `oauth2-pkce`, puis l'utilisateur est enregistré avec son `keycloakId` ; si l'une des étapes suivantes échoue, le compte Keycloak est supprimé. Réponses en cas d'erreur Keycloak : **409** username ou email déjà pris, **502** « Identity provider error » (compte admin ou client mal configuré, détail dans les logs), **503** Keycloak injoignable.

### order-service (`/api/v1/cart`, `/api/v1/orders`)
L'utilisateur est identifié par l'en-tête **`X-User-ID`** (id MongoDB de user-service).

| Méthode | Chemin | Description |
|---|---|---|
| POST | `/api/v1/cart` | Ajouter un produit au panier (vérifie produit actif, stock, utilisateur) |
| DELETE | `/api/v1/cart/items/{productId}` | Retirer une ligne du panier |
| GET | `/api/v1/cart/items` | Contenu du panier |
| POST | `/api/v1/orders` | Passer commande à partir du panier, puis le vider |

Les prix stockés sont **unitaires** ; les totaux sont calculés `prix × quantité`. Produit ou utilisateur introuvable → 404.

**Événement de commande** : après l'enregistrement, `placeOrder` publie un `OrderCreatedEvent` sur Kafka, consommé par le service notification (voir [Kafka, Spring Cloud Function et Spring Cloud Stream](#kafka-spring-cloud-function-et-spring-cloud-stream)).

## Communication entre services avant Eureka
![Approches de communication entre services : IP en dur, DNS, load balancer, config server, service registry](images/img_1.png)

## Communication entre services avec Eureka
- `order` appelle `product` et `user` via des **interfaces HTTP Spring** (`@HttpExchange`) construites sur un `RestClient` **`@LoadBalanced`** : les URL `http://PRODUCT-SERVICE` / `http://USER-SERVICE` sont résolues par Eureka.
- Un builder `RestClient` `@Primary` non load-balancé est déclaré à part : sans lui le client Eureka utiliserait le builder load-balancé et ne pourrait pas s'enregistrer.
- Un 404 distant (`HttpClientErrorException.NotFound`) est converti en « introuvable » ; les autres erreurs distantes remontent en 500.
- `@LoadBalanced` ne répartit que les appels **sortants** d'order.
- **Timeouts** sur ces clients (`ObservatoryConfiguration.requestFactory`, client HTTP du JDK) : 2 s pour la connexion, 5 s pour la lecture. Un délai dépassé lève `ResourceAccessException`, donc il est réessayé par le retry de `addToCart`. Avant : aucun délai, un service lent bloquait un thread d'order indéfiniment.
- **Retry + circuit breaker (Resilience4j)** sur `addToCart` : `@CircuitBreaker(name = "productService")` et `@Retry(name = "retryBreaker", fallbackMethod = "addToCartFallback")`, configurés dans `config/order-service.yml`. Le circuit breaker (`productService`) a une fenêtre de 10 appels, s'ouvre à 50 % d'échecs à partir de 5 appels, reste ouvert 10 s puis autorise 3 appels d'essai ; il ignore les erreurs métier (`ignoreExceptions`). Le retry (`retryBreaker`) fait 3 tentatives espacées d'1 s, **uniquement sur les erreurs réseau** (`retryExceptions: ResourceAccessException`). Si user-service ou product-service est injoignable après les 3 tentatives, ou si le circuit est ouvert (`CallNotPermittedException`, ni appel ni retry), le fallback logue l'erreur et renvoie **503** « A remote service is unavailable, please retry later ». Les erreurs métier ne sont ni réessayées, ni converties, ni comptées par le circuit breaker : elles gardent leur statut (404 produit/utilisateur introuvable, 400 stock insuffisant). Détails dans le chapitre Tolérance aux pannes.
  - Le fallback doit **relancer une exception** : s'il se termine normalement, l'ajout est considéré réussi (201) alors que rien n'est enregistré.
  - Un fallback par type d'exception technique, jamais `Exception` : sinon il intercepte aussi les erreurs métier (produit introuvable → 201).
- **État des circuit breakers : non visible.** resilience4j 2.3.0 est écrit pour l'API health de Spring Boot 3, son indicateur ne se charge pas en Boot 4 : `/actuator/health` n'a pas d'entrée `circuitBreakers` (`registerHealthIndicator` et `management.health.circuitbreakers.enabled` sont sans effet). Un `HealthIndicator` maison et un logger d'événements avaient été écrits puis retirés ; resilience4j ne logue rien par lui-même. Seul le fallback logue en ERROR.
- **Seul `addToCart` (`POST /api/v1/cart`) est protégé** : passer une commande, lire ou vider le panier appellent aussi user-service mais ne sont pas comptés.

![Propriétés du client Eureka et valeurs par défaut](images/img_2.png)

## API Gateway (Spring Cloud Gateway)

### Pourquoi une API gateway ?
Sans gateway, chaque client doit gérer seul plusieurs problèmes :
- **connaître l'URL de chaque microservice** (hôte, port, nombre d'instances), qui change à chaque déploiement : c'est le rôle de la découverte de services (Eureka) ;
- **gérer la sécurité et l'authentification** auprès de chaque service ;
- **maîtriser les URL exposées** : sans gateway, tous les endpoints de tous les services sont publics ;
- **centraliser les appels d'API** vers des services qui ont chacun leur propre URL.

### Sécurité
La gateway valide le JWT Keycloak de chaque requête et vérifie les rôles par route : voir [Sécurité avec Keycloak](#sécurité-avec-keycloak).

### C'est quoi ?
Un **point d'entrée unique** placé devant les microservices. Le client ne connaît que la gateway, pas l'architecture sous-jacente. On peut la voir comme un **reverse proxy** qui route chaque appel vers le bon service.

**Avantages**
- **Encapsulation du système** : on peut ajouter, supprimer ou modifier des services sans impacter les clients.
- **Préoccupations transverses gérées à un seul endroit** : sécurité, load balancing, rate limiting, analytics.
- **Authentification des requêtes entrantes** : seules les requêtes valides atteignent les services.
- **Agrégation** des réponses de plusieurs microservices.

**Fonctionnalités** et état dans ce projet :

| Fonctionnalité | Dans ce projet |
|---|---|
| Routage des requêtes | ✅ routes par chemin vers product, user, order et Eureka |
| Load balancing | ✅ `lb://<SERVICE>` : instances résolues via Eureka |
| Transformation requête/réponse | ✅ réécriture de chemin (`RewritePath`, `SetPath`) |
| Circuit breaker | ✅ routes product, user, order et `/eureka/main` : un breaker par service (`productBreaker`, `userBreaker`, `orderBreaker`, `eurekaBreaker`), fallback 503 (`FallbackController`) |
| Traces distribuées | ✅ via Zipkin, échantillonnage à 100 % |
| Authentification / autorisation | ✅ JWT Keycloak validé et rôles vérifiés par route (`SecurityConfig`, voir [Sécurité avec Keycloak](#sécurité-avec-keycloak)) |
| Rate limiting | ✅ route product : `RequestRateLimiter` + `RedisRateLimiter` (1 requête/s), Redis requis (voir Tolérance aux pannes) |
| Agrégation de données de plusieurs services | ❌ |

Les **filtres** interceptent les requêtes entrantes et les réponses :
- un `GlobalFilter` s'applique à toutes les routes (exemple : `LoggingFilter`) ;
- un `WebFilter` s'applique à toutes les requêtes reçues par l'application (exemple : `JwtAuthFilter`) ;
- les filtres de route ne s'appliquent qu'à leur route (`RewritePath`, `SetPath`…).

`LoggingFilter` et `JwtAuthFilter` sont dans `gateway/filter/`, désactivés (`@Component` commenté).

| Avant | Après |
|---|---|
| `JwtAuthFilter` (`WebFilter`) : refuse les requêtes sans en-tête `Bearer`, mais ne valide pas le token (TODO) | `config/SecurityConfig` (resource server OAuth2) : signature et émetteur du JWT vérifiés avec les clés de Keycloak, rôles client contrôlés par route ; `JwtAuthFilter` reste dans le code, `@Component` commenté |

## Comparaison entre configuration yml et code java
![Routes de l'API gateway : configuration YAML ou code Java](images/api%20gateway%20routes%20yaml%20vs%20java%20code%20config.png)
### Mise en place dans ce projet
- Module `gateway/` : Spring Cloud Gateway **server WebFlux** (réactif, Netty) sur le port **8080**. Spring Boot 4.2.0, comme les autres modules.
- **Configuration dans le config-server** (`config-server/src/main/resources/config/gateway.yml`), plus pratique : le `application.yaml` local ne contient que le nom et `spring.config.import`. Pour voir la configuration servie : http://localhost:8888/gateway/default.
- La gateway s'enregistre dans **Eureka** comme les autres services.
- **Eureka accessible sur 8080** grâce à deux routes vers `http://localhost:8761` :
  - `/eureka/main` (avec `SetPath=/`) pour le tableau de bord : http://localhost:8080/eureka/main ;
  - `/eureka/**` pour ses ressources statiques (CSS, JS).
- **Routes exposées** : chemins publics courts, réécrits vers l'API réelle des services.

  | Gateway (`http://localhost:8080`) | Service (via Eureka) | Chemin transmis |
  |---|---|---|
  | `/products/**` | `lb://PRODUCT-SERVICE` | `/api/v1/products/**` |
  | `/users/**` | `lb://USER-SERVICE` | `/api/v1/users/**` |
  | `/orders/**`, `/cart/**` | `lb://ORDER-SERVICE` | `/api/v1/orders/**`, `/api/v1/cart/**` |
  | `/eureka/main` | `http://localhost:8761` (propriété `eureka.dashboard.url`, `http://eureka:8761` en profil `docker`) | `/` |

  Exemple : `GET http://localhost:8080/products/12` → `GET /api/v1/products/12` sur une instance de product-service. Les chemins `/api/v1/...` ne sont pas routés par la gateway.
- **Traces** : la gateway est échantillonnée à 100 %, car sa décision d'échantillonnage est propagée aux services. La propagation de la trace vers les services nécessite `spring-boot-starter-actuator` dans la gateway.
- **Circuit breaker** sur les routes product, user, order et `/eureka/main` (un breaker par service : `productBreaker`, `userBreaker`, `orderBreaker`, `eurekaBreaker` ; Resilience4j réactif, réglages communs dans `resilience4j.circuitbreaker.configs.default` de `gateway.yml`. Avant : un seul `gatewayBreaker` partagé, product en panne ouvrait aussi le circuit de `/users` et `/cart`) : si le service ne répond pas (connexion refusée, délai dépassé) ou si le circuit est ouvert, la requête est redirigée vers `/<service>/fallback` (`FallbackController`), qui renvoie **503** « Order service is down. Please try again later. » (ou Product, User, Eureka). Une réponse 5xx du service n'est pas interceptée : le 503 d'order est transmis tel quel.
  - Le fallback accepte **toutes les méthodes** (`@RequestMapping`) : `forward:` conserve la méthode d'origine, et un `@GetMapping` répondait **405** à un `POST /cart`. Couvert par `FallbackControllerTest`.
  - **Retry** sur la route product : 3 nouvelles tentatives (**GET seulement** ; avant : GET et POST, un POST arrivé au service mais dont la réponse était perdue pouvait créer un doublon) en cas de connexion refusée, de délai dépassé ou de réponse 5xx. **L'ordre des filtres compte** : ils s'exécutent dans l'ordre de déclaration et chacun enveloppe les suivants. Sur la route product : rate limiter, circuit breaker, retry, réécriture. `.circuitBreaker(...)` doit être déclaré **avant** `.retry(...)`. Dans l'ordre inverse, le circuit breaker attrape le premier échec et renvoie le fallback sans aucun retry. Dans le bon ordre : 4 tentatives, puis un seul échec compté par le circuit breaker et le fallback 503. Couvert par `GatewayConfigTest`.
  - **Rate limiter** sur la route product, déclaré **en premier** : un seul jeton par requête client. Placé après le retry, chaque tentative consommerait un jeton et, product en panne, la 2e tentative recevrait 429 au lieu du fallback 503. La clé est l'IP du client (`getHostString()`, sans résolution DNS inverse qui bloquerait le thread Netty) ; sans adresse, pas de clé et la requête est refusée (403).
  - Limites : une seule instance de circuit breaker pour toutes les routes (product en panne peut ouvrir le circuit et couper aussi `/cart` ou `/users`) ; délai maximal par défaut d'1 s par requête, retries compris ; un retry sur `POST` peut créer un doublon si la requête est arrivée mais que la réponse s'est perdue.
- **Tests** : `GatewayConfigTest` charge les routes Java de `GatewayConfig` (sans config-server ni Eureka) et fait passer chaque requête par la chaîne de filtres de sa route. Il vérifie, pour chaque chemin public, la route choisie et le chemin transmis, que les chemins `/api/v1/...` ne sont pas routés, que la route product répond **429** quand le quota est dépassé, et que product en panne donne 4 tentatives, un seul jeton consommé et le fallback 503 (le `RedisRateLimiter` est simulé : pas besoin de Redis).

### Routes en YAML ou en Java
Les deux syntaxes sont équivalentes, mais il ne faut **en garder qu'une active** :
- **YAML** (`spring.cloud.gateway.server.webflux.routes`) : la configuration est centralisée dans le config-server et modifiable sans recompiler. Version conservée en commentaire dans `gateway.yml`.
- **Java** (bean `RouteLocator` construit avec `RouteLocatorBuilder`) : typé et plus souple, par exemple pour des prédicats ou filtres sur mesure. **Utilisé ici** : `gateway/config/GatewayConfig`.

### Filtre RewritePath
Il permet d'exposer un chemin différent du vrai endpoint du service, par exemple `/products` au lieu de `/api/v1/products`.

En YAML (`gateway.yml`, en commentaire) :
```yaml
spring:
  cloud:
    gateway:
      server:
        webflux:
          routes:
            - id: user-service
              uri: lb://USER-SERVICE
              predicates:
                - Path=/users/**
              filters:
                - "RewritePath=/users(?<segment>/?.*), /api/v1/users${segment}"
```

En Java (version active, `GatewayConfig`) :
```java
builder.routes()
        .route("product-service", r -> r.path("/products/**")
                .filters(f -> f
                        .requestRateLimiter(config -> config.setKeyResolver(keyResolver()).setRateLimiter(redisRateLimiter()))
                        .circuitBreaker(c -> c.setName("productBreaker").setFallbackUri("forward:/products/fallback"))
                        .retry(retryConfig -> retryConfig.setRetries(3).setMethods(HttpMethod.GET, HttpMethod.POST))
                        .rewritePath("/products(?<segment>/?.*)", "/api/v1/products${segment}"))
                .uri("lb://PRODUCT-SERVICE"))
        .build();
```

Points d'attention :
- **Le prédicat `Path` porte sur le chemin public** (`/products/**`), pas sur le chemin du service. Avec `Path=/api/v1/products/**` :
  - `/products/12` ne correspond à aucune route : 404 renvoyé par la gateway ;
  - `/api/v1/products/12` est réécrit **en double** en `/api/v1/api/v1/products/12` (404 du service), car la regex n'est pas ancrée : `/products/12` est trouvé à l'intérieur du chemin.
- **Le `/` doit être dans le groupe capturé** : `/products(?<segment>/?.*)`. Avec `/products/(?<segment>/?.*)` :
  - `/products` n'est pas réécrit et arrive tel quel au service. Il répond **404** (et répondait 403 tant que `/error` n'était pas en `permitAll` dans le `SecurityConfig` des services) ;
  - `/products/12` devient `/api/v1/products12`.
- En YAML, la valeur du filtre est entre guillemets, avec la regex et le remplacement séparés par une virgule.

### Design patterns d'API gateway
- **Single Entry Point** (point d'entrée unique) : une seule gateway pour tous les clients, qui route vers les services. **C'est le pattern utilisé ici.**
- **BFF (Backend for Frontend)** : une gateway par type de client (web, mobile, partenaires…), car leurs besoins ne sont pas les mêmes. Chaque réponse est optimisée pour le client qui la reçoit : champs utiles, taille, format.
- **Aggregation Gateway** : la gateway appelle plusieurs microservices et agrège leurs réponses en un seul message renvoyé au front. Exemple : une page commande avec le détail de l'utilisateur et des produits. Cela évite au client plusieurs allers-retours.
- **Gateway Offloading** : on déporte dans la gateway les préoccupations transverses (authentification, TLS, rate limiting, logs, traces) pour que les services n'aient pas à les implémenter.

## Tolérance aux pannes (fault tolerance)

### Pourquoi ?
Une application doit continuer à fonctionner, même en mode dégradé, quand une de ses parties a un problème. C'est particulièrement important avec des microservices, où chaque requête traverse plusieurs services et le réseau :
- **Isolation des pannes** : une panne ne doit pas se propager en cascade aux autres services. Par exemple, order ne doit pas tomber parce que user-service est arrêté.
- **Latence réseau** : chaque appel entre services passe par le réseau, qui peut être lent ou coupé.
- **Déploiements** : un service redémarre ou est mis à jour pendant que les autres continuent à l'appeler.
- **Complexité accrue** : plus il y a de services et d'appels, plus il y a de points de défaillance possibles.
- **Élasticité** : des instances apparaissent et disparaissent selon la charge, et un appel peut tomber sur une instance qui vient de s'arrêter.
- **Pannes externes** : une API tierce (paiement, mail…) peut être indisponible sans que l'on puisse agir dessus.

### Types de pannes et parades

| Panne | Exemples | Parades |
|---|---|---|
| **Réseau** | mauvaise connexion, trafic saturé, panne matérielle | **retry** (réessayer un nombre limité de fois avant d'abandonner), **timeout** (ne pas attendre indéfiniment : abandonner après 3 à 5 s avec un message d'erreur clair), **fallback** (réponse de repli du type « le service est indisponible, veuillez réessayer ultérieurement ») |
| **Service indisponible** | un microservice plante | **circuit breaker** (on « débranche » le service en panne et on arrête de l'appeler), **load balancing** (plusieurs instances, appels envoyés aux instances en marche), **service discovery** (Eureka ne garde que les instances qui envoient leur heartbeat) |
| **Latence élevée** | trop de requêtes sur l'API, base de données lente, API externe lente | **cache** (Redis, Hazelcast : garder les données souvent lues pour soulager la base et réduire le temps de réponse), **traitement asynchrone** (envoyer le travail dans une file Kafka/RabbitMQ et le traiter en tâche de fond au lieu de faire attendre l'utilisateur), **timeout + fallback** (couper un appel trop lent et renvoyer une réponse par défaut, par exemple une liste de produits en cache) |

### Resilience4j
Bibliothèque de résilience : elle permet à l'application de se rétablir rapidement après un problème. Elle s'intègre à Spring Boot (annotations, configuration YAML, métriques Actuator/Micrometer) et repose sur la programmation fonctionnelle : chaque mécanisme « décore » un appel (`Supplier`, `Function`…), et les décorateurs se combinent. Elle a pris la suite de **Netflix Hystrix**, qui est en maintenance depuis 2018.

Modules :
- **Retry** : réessaie un appel en échec. C'est utile pour les erreurs passagères (réseau instable, service momentanément surchargé), mais à éviter quand la panne dure ou est définitive : on ne fait qu'ajouter de la charge et de l'attente. Il faut aussi éviter de réessayer une opération non idempotente (un `POST` peut créer un doublon).
- **Circuit breaker** : un interrupteur devant le service appelé.
  - États :
    - `CLOSED` : les appels passent, et les échecs sont comptés sur une fenêtre glissante.
    - `OPEN` : au-delà du seuil d'échecs, le circuit s'ouvre et plus aucun appel ne part ; l'appelant reçoit une `CallNotPermittedException`.
    - `HALF_OPEN` : après un délai, quelques appels d'essai sont autorisés. S'ils réussissent, le circuit se referme, sinon il se rouvre.
  - États spéciaux : `DISABLED` (toujours passant, sans comptage), `FORCED_OPEN` (toujours ouvert) et `METRICS_ONLY` (toujours passant, mais les métriques sont calculées).
- **Rate limiter** : limite le nombre d'appels par période. Il sert à se protéger du trafic excessif ou d'un DDoS, à freiner le web scraping et les attaques par force brute sur le login.
- **Bulkhead** : cloisonne les ressources (nombre d'appels simultanés par sémaphore, ou pool de threads dédié). Un composant lent ne peut pas épuiser les threads et bloquer les autres.
- **Time limiter** : impose un délai maximal à un appel asynchrone ou réactif.
- **Fallback** et **dégradation gracieuse** : quand un mécanisme coupe l'appel, on renvoie une réponse de repli (message d'erreur clair, données par défaut ou en cache) plutôt qu'une erreur brute.

Les tests de charge (rafales de requêtes sur un endpoint limité, par exemple) se font avec **Apache JMeter**.

### Mise en place dans ce projet

| Mécanisme | Où | Réglages | Comportement |
|---|---|---|---|
| Circuit breaker | **gateway** : routes product, user, order et `/eureka/main` | un breaker par service, réglages `configs.default` dans `gateway.yml` : fenêtre de 10 appels, ouverture à 50 % d'échecs à partir de 5 appels, 10 s ouvert, 3 appels d'essai | connexion refusée, délai dépassé (1 s par défaut) ou circuit ouvert → `forward:/<service>/fallback` → **503** (`FallbackController`) |
| Retry | **gateway** : route product | `.retry(...)` : 3 nouvelles tentatives, GET seulement | sur connexion refusée, délai dépassé ou 5xx ; le circuit breaker est déclaré avant le retry et ne compte donc qu'un échec après les 4 tentatives (voir le chapitre API Gateway) |
| Rate limiter | **gateway** : route product | `RequestRateLimiter` + `RedisRateLimiter(1, 1, 1)` : 1 requête par seconde, rafale de 1, clé = utilisateur du JWT (`user:<sub>`) si la requête est authentifiée, sinon IP du client (`KeyResolver`) ; premier filtre de la route | requête refusée → **429 Too Many Requests** ; compteurs stockés dans **Redis** |
| Circuit breaker | **order** : `CartServiceImpl.addToCart` | `productService` dans `order-service.yml` (mêmes valeurs que la gateway) | `@CircuitBreaker` **sans fallback**, enveloppé par le retry ci-dessous ; circuit ouvert → `CallNotPermittedException` → fallback du retry → **503** immédiat, sans appel distant. Les erreurs métier sont ignorées (`ignoreExceptions`) : quelques 404 ne peuvent pas ouvrir le circuit pour tout le monde. État non visible dans `/actuator/health` (resilience4j 2.3.0 incompatible avec l'API health de Boot 4) |
| Retry | **order** : `CartServiceImpl.addToCart` | `@Retry(name = "retryBreaker", fallbackMethod = "addToCartFallback")` : `maxAttempts: 3`, `waitDuration: 1s`, `retryExceptions: ResourceAccessException` | erreur réseau : 3 tentatives espacées d'1 s, puis fallback → **503** ; erreur métier : un seul appel, 404/400 ; chaque tentative est loguée (« Adding product … to cart of user … ») |
| Rate limiter | **order** : `GET /message` (`MessageController`) | `@RateLimiter(name = "rateLimiter")` : `limitForPeriod: 1`, `limitRefreshPeriod: 4s`, `timeoutDuration: 0s` | 1 appel autorisé toutes les 4 s, les suivants refusés immédiatement ; le fallback (typé `RequestNotPermitted`) répond **429** « Service indisponible : RateLimiter 'rateLimiter' does not permit further calls » |

Points d'attention :
- **Deux niveaux de rate limiting.** Celui de la gateway ne protège que `/products/**`. `/message` n'est pas routé par la gateway : il faut l'appeler directement sur order (`:8083/message`), et c'est le rate limiter d'order qui s'applique. Avec `limitForPeriod: 1`, une rafale JMeter de 10 requêtes donne **1 succès et 9 refus** (2 et 8 quand la valeur était 2).
- **Périodes fixes côté Resilience4j.** Les périodes du rate limiter commencent à la création du limiteur : une rafale à cheval sur deux périodes peut obtenir le quota des deux. Côté gateway, `RedisRateLimiter` utilise un *token bucket*.
- **Statut des refus.** Les deux rate limiters répondent **429** : JMeter compte les refus directement sur le code HTTP.
- **Redis** : la gateway dépend de `spring-boot-starter-data-redis-reactive` et se connecte au Redis par défaut (`localhost:6379`, aucune propriété `spring.data.redis` dans `gateway.yml`) ; en profil `docker`, `gateway-docker.yml` fixe `spring.data.redis.host: redis`. Redis est lancé par le `docker-compose.yaml` racine (service `redis`, conteneur `shop-redis`). Si Redis est injoignable, `RedisRateLimiter` laisse passer les requêtes sans erreur.
- **Ordre retry / circuit breaker dans order.** Resilience4j enveloppe `Retry( CircuitBreaker( méthode ) )`. Le fallback doit être sur `@Retry` (l'extérieur) : posé sur `@CircuitBreaker`, il convertirait l'erreur réseau avant que le retry la voie, et il n'y aurait qu'une tentative. Les fallbacks sont **typés** (`ResourceAccessException`, `CallNotPermittedException`) : un fallback qui prend `Exception` transformerait aussi les erreurs métier en 503, et `retryExceptions` évite de réessayer une erreur métier qui ne changera pas.
- **Tests** (`OrderIntegrationTest`) : 3 tentatives puis 503 quand user-service est injoignable, 503 sans appel quand le circuit est ouvert, 404 et un seul appel quand le produit n'existe pas (erreur non comptée par le circuit breaker), 429 au 3e appel à `/message` (le profil `test` fixe `limitForPeriod: 2` et une période d'1 h pour éviter un changement de période en cours de test).
- **Timeouts** sur les clients HTTP d'order (`ProductClient`, `UserClient`) : 2 s de connexion, 5 s de lecture. Derrière la gateway, son délai d'1 s (retries compris) coupe la requête avant.
- **Pas encore utilisés** : bulkhead, cache, traitement asynchrone, retry et rate limiting sur les autres routes de la gateway.

## Communication asynchrone (RabbitMQ)

### Pourquoi ?
![Techniques d'échange de données : requête/réponse, batch, files de messages, event streaming](images/techniques%20to%20send%20data.png)

Au lieu que les services s'appellent directement (HTTP synchrone : l'appelant attend la réponse et échoue si la cible est en panne), ils passent par une **file de messages** gérée par un *broker*. Le producteur dépose le message et continue son travail ; le consommateur le traite quand il est disponible. Si le service cible est en panne, le message **reste dans la file** le temps qu'il revienne, puis il est traité.

- **Découplage** : le producteur ne connaît pas les consommateurs (ni leur adresse, ni leur nombre) ; on peut en ajouter sans le modifier.
- **Non bloquant** : la requête de l'utilisateur ne dépend plus du temps de traitement ni de la disponibilité des services en aval.
- **Scalabilité** : plusieurs instances d'un consommateur se partagent la même file (*competing consumers*) ; la file absorbe les pics de charge.
- **Tolérance aux pannes** : le message survit à l'arrêt du consommateur, à condition que la file soit *durable* et le message *persistant* (c'est le cas ici : files déclarées `durable`, messages persistants par défaut avec `RabbitTemplate`).
- Modèle naturel des architectures **serverless** et orientées événements (une fonction déclenchée par l'arrivée d'un message).
- **Contreparties** : cohérence à terme (le consommateur traite *plus tard*), livraison « au moins une fois » (un message peut être reçu deux fois : le traitement doit être idempotent), et un composant de plus à exploiter (le broker).

Autres solutions : **Amazon SQS** (Simple Queue Service, file managée d'AWS, souvent couplée à SNS pour le *fan-out*), Apache **Kafka** (journal d'événements distribué, rejouable), Azure Service Bus, Google Pub/Sub.

### Exchange, bindings, queue
```text
 producteur ──message + clé de routage──► EXCHANGE ──binding (clé / motif)──► QUEUE ──► consommateur
                                       (bureau de poste)                     (boîte aux lettres)
```
- L'**exchange** est le bureau de poste : il reçoit chaque message et applique une logique de routage. Un producteur publie toujours sur un exchange, jamais directement dans une file.
- Les **bindings** relient l'exchange aux files : ce sont les règles (clé ou motif de routage) qui envoient chaque message dans la ou les bonnes files.
- La **queue** stocke les messages jusqu'à leur consommation. Le **consumer** s'abonne (*subscribe*) à la file pour récupérer les messages ; il les acquitte (*ack*) une fois traités, sinon ils sont redistribués.
- Un message qu'aucun binding ne fait correspondre est **jeté sans erreur** (sauf option `mandatory` ou *alternate exchange*).

### Types d'exchange
![Types d'exchange RabbitMQ](images/RabbitMQ%20exchange%20types.png)

| Type | Routage | Exemple |
|---|---|---|
| **direct** | vers la file dont la clé de binding est **égale** à la clé de routage | clé `order.created` → file liée avec `order.created` |
| **fanout** | **diffusion** à toutes les files liées, la clé est ignorée | un événement envoyé à la fois aux notifications, à l'analytique, à l'audit |
| **topic** | **motifs** sur une clé découpée par des points : `*` = exactement un mot, `#` = zéro ou plusieurs mots | `order.*` reçoit `order.created` et `order.cancelled` ; `order.#` reçoit aussi `order.payment.failed` |
| **headers** | sur des couples **clé-valeur des en-têtes** du message (`x-match: all` ou `any`), la clé de routage est ignorée | `type=order`, `region=eu` |

RabbitMQ fournit aussi un *default exchange* (direct, sans nom) où chaque file est liée avec son propre nom : publier avec la clé `order.queue` dépose directement dans cette file.

### Mise en place dans ce projet
> **Remplacé par Kafka + Spring Cloud Stream** (voir [chapitre suivant](#kafka-spring-cloud-function-et-spring-cloud-stream)) : le code RabbitMQ décrit ici est conservé en commentaire dans order et notification.

Ajout d'un **service de notification** qui consomme les événements de commande publiés par order.

```text
 order-service :8083                                                         notification :8086
 placeOrder() ──OrderCreatedEvent (JSON)──► order.exchange ──order.key──► order.queue ──► OrderEventConsumer
             RabbitTemplate.convertAndSend   (topic, durable)  (binding)     (durable)     @RabbitListener
```

| Élément | Où | Détail |
|---|---|---|
| Producteur | `order` : `OrderServiceImpl.placeOrder` | après l'enregistrement de la commande et le vidage du panier, `rabbitTemplate.convertAndSend(exchangeName, orderKey, event)` ; exchange et clé injectés par `@Value` depuis `rabbitmq.exchange.name` / `rabbitmq.routing.key` |
| Topologie | `RabbitMQConfiguration` dans **order et notification** | exchange topic durable `order.exchange`, file durable `order.queue`, binding `order.key`. Les deux services la déclarent : la déclaration est idempotente, le premier démarré la crée (si les paramètres diffèrent, RabbitMQ refuse la seconde). Dans order, un `RabbitAdmin` la déclare à la première connexion |
| Consommateur | `notification` : `consumer/OrderEventConsumer` | `@RabbitListener(queues = "${rabbitmq.queue.name}")`, logue l'événement reçu (`Order event consumed …`) ; l'envoi réel d'une notification (mail, SMS) reste à écrire |
| Sérialisation | `JacksonJsonMessageConverter` des deux côtés | message en JSON. Côté consommateur, le type est déduit du paramètre de la méthode `@RabbitListener` (l'en-tête `__TypeId__` porte la classe d'order, absente de notification) |
| Noms | `rabbitmq.*` | dans `config-server/.../config/order-service.yml` pour order, dans `notification/src/main/resources/application.yaml` pour notification : **à garder identiques** |

**DTO de communication** : les services échangent des DTO, jamais leurs entités JPA. `OrderCreatedEvent` (`orderId`, `userId`, `status`, `items`, `totalAmount`, `createdAt`) et `OrderItemDTO` (`id`, `productId`, `quantity`, `price` unitaire, `subTotal`) sont **dupliqués** dans `order/dto` et `notification/dto` (pas de bibliothèque partagée) : chaque service reste indépendant, mais un champ renommé d'un côté arrive vide de l'autre. Les faire évoluer ensemble, en ajoutant des champs plutôt qu'en les renommant.

Le service **notification** (`notification/`, port **8086**, Spring Boot 4.2.0, `spring-cloud-stream` + binder Kafka ; `spring-boot-starter-rabbitmq` de l'époque RabbitMQ est commenté dans le pom) est autonome : sa configuration est dans son propre `application.yaml` (pas de config-server, pas d'Eureka, pas d'API métier ; serveur web uniquement pour actuator : `/actuator/health`, `/actuator/prometheus`). Lancement : `cd notification && ./mvnw spring-boot:run`.

**Points d'attention**
- **Clé de routage exacte** : un message dont la clé ne correspond à aucun binding est jeté sans erreur (une clé `.order.key` faisait disparaître tous les événements). Pas de `mandatory` ni de *publisher confirms* : order ne sait pas si le message a été routé.
- **Envoi avant le commit** : l'événement est publié dans la transaction de `placeOrder`. Si le commit échoue, il est quand même parti ; si RabbitMQ est injoignable, la commande échoue (500). Le pattern *transactional outbox* règle ces deux cas.
- **Pas de file d'erreurs (DLQ)** : si le consommateur lève une exception, le message est remis dans la file et redistribué en boucle (un message JSON illisible est, lui, rejeté et perdu).
- **Tests** : dans order, `RabbitTemplate` est mocké dans les tests Spring (pas de broker) et `OrderServiceTest` vérifie l'exchange, la clé et le contenu de l'`OrderCreatedEvent`. Aucun test ne passe par un vrai broker ; notification n'a qu'un test de chargement du contexte.

### Connexion au RabbitMQ cloud (CloudAMQP)
Le broker utilisé est une instance **CloudAMQP** (RabbitMQ managé) : plus besoin du conteneur `rabbitmq` local. La connexion passe par les variables d'environnement lues dans `spring.rabbitmq` :

```properties
# .env du module (gitignoré) : order, product, user, config-server, notification
RABBITMQ_HOST=<serveur>.rmq.cloudamqp.com
RABBITMQ_PORT=5672
RABBITMQ_USERNAME=<utilisateur>
RABBITMQ_PASSWORD=<mot de passe>
RABBITMQ_VIRTUAL_HOST=<utilisateur>
```

- Valeurs dans la page *Details* de l'instance CloudAMQP (ou dans son URL `amqp://utilisateur:motdepasse@serveur/vhost`).
- **Sur CloudAMQP, le vhost est égal au nom d'utilisateur**, pas au nom du serveur. Avec un mauvais vhost, la connexion est refusée : `NOT_ALLOWED - vhost … not found` (reply-code 530).
- Port **5672** = AMQP sans TLS. Pour TLS (5671), il faudrait en plus `spring.rabbitmq.ssl.enabled: true` (non configuré).
- L'interface d'administration (files, messages en attente, débit) est accessible depuis la console CloudAMQP (*RabbitMQ Manager*) ; en local, http://localhost:15672.
- Tous les services qui dépendent d'AMQP (Spring Cloud Bus compris) doivent pointer vers le **même** broker et le même vhost.
- Chargement du `.env` : voir [Variables d'environnement](#variables-denvironnement) (notification et order le reçoivent aussi via les configurations de lancement IntelliJ).

## Kafka, Spring Cloud Function et Spring Cloud Stream

La communication asynchrone order → notification est passée de RabbitMQ à **Kafka**, via **Spring Cloud Stream** : le code ne dépend plus du broker, seul le *binder* (dépendance Maven) et la configuration YAML changent. Le code RabbitMQ est conservé en commentaire (`RabbitMQConfiguration`, `@RabbitListener`, `RabbitTemplate`).

| | Avant (RabbitMQ, commenté) | Après (Kafka + Spring Cloud Stream) |
|---|---|---|
| Envoi (order) | `rabbitTemplate.convertAndSend(exchangeName, orderKey, event)` | `streamBridge.send("placeOrder-out-0", event)` |
| Réception (notification) | `@RabbitListener(queues = "${rabbitmq.queue.name}")` | bean `Consumer<OrderCreatedEvent> consumeOrderEvent()` |
| Topologie | beans `Queue` / `TopicExchange` / `Binding` dans `RabbitMQConfiguration` (order et notification) | créée par le binder à partir du YAML (`spring.cloud.stream.bindings.*`) |
| Destination | exchange `order.exchange` → clé `order.key` → file `order.queue` | topic `order.exchange.new`, groupe `notification-group` |
| Dépendances | `spring-boot-starter-amqp` / `-rabbitmq` | `spring-cloud-stream` + `spring-cloud-stream-binder-kafka` |

### Kafka
**Apache Kafka** est une plateforme open source distribuée de **streaming d'événements**, sur le modèle **publish / subscribe**.

Image : un groupe WhatsApp. Une personne envoie un message, tous les membres du groupe y ont accès ; le groupe est un **topic**. Les messages ne sont pas perdus : un membre déconnecté ne reçoit pas le message sur le moment, mais le reçoit à sa reconnexion (Kafka **conserve** les messages sur disque pendant une durée de rétention, qu'ils aient été lus ou non).

**Modèles de messagerie**

| Modèle | Principe | Broker « naturel » |
|---|---|---|
| **File** (*point-to-point*) | un message est consommé par **un seul** consommateur, puis retiré de la file | RabbitMQ (qui sait aussi faire du pub/sub avec les exchanges *fanout* / *topic*) |
| **Publish / subscribe** | un message est diffusé à **plusieurs** consommateurs | Kafka (chaque *consumer group* reçoit tous les messages) |

![Différences entre RabbitMQ et Kafka](images/differences%20kafka%20rabbitMQ.png)
![Comparaison Kafka / RabbitMQ : stockage, consommateurs, ordre, débit](images/difference%20kafka%20rabbitMQ.png)

**Kafka n'est pas une base de données** : on ne peut pas faire de requêtes pour rechercher des données, seulement lire un topic dans l'ordre à partir d'une position (offset).

### Architecture et composants

| Composant | Rôle |
|---|---|
| **Event** | action ou message envoyé à Kafka par le producer (clé facultative + valeur + en-têtes) |
| **Producer** | application qui produit le message / l'événement (ici order) |
| **Consumer** | application qui lit les messages dans Kafka (ici notification) |
| **Topic** | canal qui reçoit les messages ; sépare les messages selon leur nature ou leur origine (ex. un topic des commandes) |
| **Partition** | un topic est découpé en partitions, des journaux ordonnés et indépendants qui permettent de répartir la charge. L'ordre n'est garanti **qu'à l'intérieur d'une partition** |
| **Offset** | indice (position) d'un message dans une partition. Chaque consumer group mémorise le sien : on peut **rejouer** des messages en revenant à un offset antérieur |
| **Consumer group** | groupe de consommateurs qui se partagent un topic : chaque partition est lue par **un seul** membre du groupe. Un message est donc traité **une fois par groupe** ; deux groupes différents reçoivent chacun tous les messages |
| **Consumer rebalancing** | redistribution des partitions entre les membres d'un groupe quand un consommateur rejoint ou quitte le groupe (arrêt, crash, nouvelle instance). Pendant le rebalancing, la consommation du groupe est brièvement suspendue |

![Terminologie Kafka (analogie WhatsApp) : event, producer, consumer, topic, partition](images/kafka%20terminologie.png)
![Terminologie Kafka (analogie WhatsApp) : consumer group, offset, broker, ZooKeeper](images/kafka%20terminologie%202.png)

**Clé et partition** : la partition d'un message est choisie à partir du **hash de sa clé**. Tous les messages de même clé (par exemple `rider123`) vont dans la même partition, donc sont lus **dans l'ordre**. Sans clé, les messages sont répartis entre les partitions (pas d'ordre global). Plus de consommateurs que de partitions dans un groupe = des consommateurs inactifs.

**Cluster et brokers** : un cluster Kafka est composé de plusieurs **brokers** (instances de Kafka) qui se répartissent les partitions et les répliquent (*replication factor*) pour tenir la charge et survivre à une panne. Le cluster a besoin d'un gestionnaire (élection des leaders de partition, métadonnées) : historiquement **ZooKeeper**, aujourd'hui le mode **KRaft** (*Kafka Raft*, consensus intégré à Kafka, ZooKeeper supprimé depuis Kafka 4.0). Le conteneur du projet tourne en KRaft, un seul nœud à la fois broker et controller.

![Concepts Kafka : rétention, réplication, acquittement du producer, DLQ, Kafka Connect, Kafka Streams](images/kafka%20concepts.png)

**Utilisations de Kafka** : messagerie, suivi d'activité d'un site web (*activity tracking*), métriques, agrégation de logs, *stream processing*, *event sourcing*, journal de commits (*commit log*).

### Kafka en local (`docker-compose.yaml`)
Services `kafka` (image `apache/kafka:4.1.2`, KRaft, port **9092** pour les applications, `kafka:29092` entre conteneurs, 3 partitions par défaut, volume `kafka_data`) et `kafka-ui` (interface web sur http://localhost:8087).

```bash
docker compose up -d kafka kafka-ui
```

Les scripts sont dans `/opt/kafka/bin/` dans l'image `apache/kafka` (les commandes courtes `kafka-topics` sans `.sh` sont celles des images Confluent). Depuis PowerShell, chaque commande peut être lancée directement avec `docker exec -it kafka …` ; ou ouvrir un shell dans le conteneur avec `docker exec -it kafka bash`.

```bash
# créer un topic (3 partitions, 1 réplique : un seul broker)
docker exec -it kafka /opt/kafka/bin/kafka-topics.sh --create --topic orders --bootstrap-server localhost:9092 --partitions 3 --replication-factor 1
# lister / décrire / supprimer
docker exec -it kafka /opt/kafka/bin/kafka-topics.sh --list --bootstrap-server localhost:9092
docker exec -it kafka /opt/kafka/bin/kafka-topics.sh --describe --topic orders --bootstrap-server localhost:9092
docker exec -it kafka /opt/kafka/bin/kafka-topics.sh --delete --topic orders --bootstrap-server localhost:9092

# envoyer des messages (une ligne = un message)
docker exec -it kafka /opt/kafka/bin/kafka-console-producer.sh --topic orders --bootstrap-server localhost:9092
# avec une clé : la saisie "user1:hello" envoie la valeur "hello" avec la clé "user1"
docker exec -it kafka /opt/kafka/bin/kafka-console-producer.sh --topic orders --bootstrap-server localhost:9092 --property "parse.key=true" --property "key.separator=:"

# lire depuis le début, éventuellement dans un consumer group
docker exec -it kafka /opt/kafka/bin/kafka-console-consumer.sh --topic orders --from-beginning --bootstrap-server localhost:9092 --group my-group

# état d'un consumer group
docker exec -it kafka /opt/kafka/bin/kafka-consumer-groups.sh --bootstrap-server localhost:9092 --describe --group my-group
```

Sortie de `--describe` d'un topic : une ligne par partition, avec son **Leader** (broker qui la sert), ses **Replicas** (brokers qui en ont une copie) et l'**Isr** (*in-sync replicas*, copies à jour). Avec un seul broker, tout vaut `1`.

Sortie de `--describe` d'un consumer group :

```text
GROUP     TOPIC   PARTITION  CURRENT-OFFSET  LOG-END-OFFSET  LAG  CONSUMER-ID              HOST        CLIENT-ID
my-group  orders  0          1               1               0    console-consumer-7130…   /127.0.0.1  console-consumer
my-group  orders  1          3               3               0    console-consumer-7130…   /127.0.0.1  console-consumer
my-group  orders  2          10              10              0    console-consumer-df4d…   /127.0.0.1  console-consumer
```

| Colonne | Signification |
|---|---|
| `PARTITION` | partition du topic |
| `CURRENT-OFFSET` | prochain offset que le groupe lira dans cette partition (dernière position commitée) |
| `LOG-END-OFFSET` | offset du prochain message qui sera écrit dans la partition (nombre total de messages écrits) |
| `LAG` | `LOG-END-OFFSET − CURRENT-OFFSET` : messages pas encore lus par le groupe (0 = à jour) |
| `CONSUMER-ID`, `HOST`, `CLIENT-ID` | consommateur à qui la partition est assignée ; vides si le groupe n'a pas de membre actif (`Consumer group 'my-group' has no active members`) |

Ici, deux consommateurs du même groupe se partagent les 3 partitions (l'un lit 0 et 1, l'autre 2).

**Comportements observés**
- Deux consommateurs **dans le même groupe** : chaque message n'est reçu que par **un seul** des deux (chacun lit ses partitions, d'où l'impression qu'ils consomment « à tour de rôle »).
- Deux consommateurs **dans des groupes différents** : chacun reçoit **tous** les messages. Sans `--group`, le consommateur console crée un groupe aléatoire (`console-consumer-XXXX`) à chaque lancement.
- Un **nouveau groupe** ne connaît pas encore d'offset : avec `--from-beginning`, il lit tout l'historique du topic, sinon seulement les nouveaux messages. Un groupe **existant** reprend là où il s'était arrêté (offset commité), `--from-beginning` est alors ignoré.
- Kafka a beaucoup de propriétés (rétention, réplication, taille des messages, acquittements du producer…), réglables par topic, par broker ou par client.

### Spring Cloud Function
On écrit la logique métier sous forme de **fonctions Java standard**, déclarées comme beans :

| Interface | Rôle | Binding Stream |
|---|---|---|
| `Supplier<T>` | produit des messages (appelé périodiquement par Stream) | `<nom>-out-0` |
| `Function<T, R>` | reçoit un message et en renvoie un autre | `<nom>-in-0` → `<nom>-out-0` |
| `Consumer<T>` | reçoit un message, ne renvoie rien | `<nom>-in-0` |

La même fonction peut être exposée en HTTP, branchée sur Kafka ou RabbitMQ, ou déployée sur AWS Lambda, **par configuration**. Avantage : un code simple, sans le boilerplate contrôleur / service / listener, et **indépendant du broker**.

### Spring Cloud Stream
Spring Cloud Stream relie ces fonctions à un broker :
- le **binder** (`spring-cloud-stream-binder-kafka` ou `-rabbit`) fait le lien avec le broker ; changer de broker = changer de dépendance et de configuration, pas de code ;
- un **binding** (`<fonction>-in-0` / `-out-0`) associe une entrée ou une sortie à une **destination** (topic Kafka, exchange RabbitMQ) ;
- la conversion du message (JSON ↔ objet Java) est faite selon le `contentType` et le type du paramètre de la fonction ;
- la topologie (topic, exchange, file) est créée par le binder à partir du YAML : la configuration YAML **remplace** la configuration Java (beans `Queue` / `Exchange` / `Binding` de `RabbitMQConfiguration`, désormais commentés) ;
- pour envoyer un message depuis du code impératif (un service appelé par un contrôleur, pas un `Supplier`), on utilise **`StreamBridge`**.

### Mise en place dans ce projet

```text
 order-service :8083                                                     notification :8086
 placeOrder() ──StreamBridge.send("placeOrder-out-0", OrderCreatedEvent)──► topic Kafka ──► Consumer<OrderCreatedEvent>
                                                                         order.exchange.new    consumeOrderEvent
                                                                                               (groupe notification-group)
```

| Élément | Où | Détail |
|---|---|---|
| Producteur | `order` : `OrderServiceImpl.placeOrder` | après l'enregistrement et le vidage du panier, `streamBridge.send("placeOrder-out-0", event)` (sans clé : pas d'ordre garanti entre commandes) |
| Binding de sortie | `config-server/.../config/order-service.yml` | `spring.cloud.stream.bindings.placeOrder-out-0.destination: order.exchange.new`, `contentType: application/json`, `spring.cloud.stream.kafka.binder.brokers: localhost:9092`. Le nom passé à `StreamBridge` doit être **exactement** celui du binding, sinon Stream crée un binding non configuré (destination = le nom lui-même) |
| Consommateur | `notification` : `consumer/OrderEventConsumer` | bean `Consumer<OrderCreatedEvent> consumeOrderEvent()` qui logue `Order event consumed …` |
| Binding d'entrée | `notification/src/main/resources/application.yaml` | `spring.cloud.function.definition: consumeOrderEvent`, `bindings.consumeOrderEvent-in-0` : `destination: order.exchange.new`, `group: notification-group`, `contentType: application/json` ; brokers `localhost:9092` |
| Dépendances | `order/pom.xml`, `notification/pom.xml` | `spring-cloud-stream` + `spring-cloud-stream-binder-kafka` (binder Rabbit, `spring-boot-starter-amqp` / `-rabbitmq` et, dans order, `spring-cloud-bus` commentés) ; notification a `spring-cloud-stream-test-binder` en test |

- **Topic** : `order.exchange.new` (nom hérité de l'exchange RabbitMQ) est créé automatiquement par le binder au premier usage (`autoCreateTopics`, activé par défaut).
- **Groupe nommé** (`notification-group`) : les offsets sont mémorisés, donc les commandes passées pendant que notification est arrêté sont lues à son redémarrage ; plusieurs instances de notification se partagent les partitions (chaque événement traité une fois). Sans `group`, Stream utilise un groupe anonyme qui ne lit que les nouveaux messages.
- **Destination identique** des deux côtés : un nom différent ne provoque pas d'erreur, les messages partent simplement dans un autre topic.
- **Messages en échec** (JSON illisible, exception du consumer) : 3 tentatives (`consumer.max-attempts`), puis envoi dans le topic **`order.exchange.new.dlq`** (`enableDlq`, `dlqName` dans `notification/application.yaml`) au lieu d'un rejeu sans fin. Test : kafka-ui → topic `order.exchange.new` → Produce message `pas du json` → le message apparaît dans `order.exchange.new.dlq`. Pas d'idempotence côté consommateur (il ne fait que journaliser).
- Les **DTO** restent dupliqués dans `order/dto` et `notification/dto` (voir [Communication asynchrone](#communication-asynchrone-rabbitmq)).
- **Tests** : dans order, `StreamBridge` est mocké (`@MockitoBean` dans les tests Spring, `@Mock` dans `OrderServiceTest`, qui vérifie le nom du binding et chaque champ de l'`OrderCreatedEvent`). Aucun test ne passe par un vrai Kafka.

**Points d'attention**
- L'événement est toujours envoyé **dans la transaction, avant le commit** (pas d'*outbox*) ; si Kafka est injoignable, l'envoi bloque jusqu'au délai du producer Kafka (`max.block.ms`, 60 s par défaut) avant d'échouer.
- Le broker est écrit en dur (pas de variable d'environnement) : `localhost:9092` en local, `kafka:29092` en profil `docker` (`order-service-docker.yml`, `notification/application-docker.yaml`). Depuis un conteneur, jamais `kafka:9092` : sur ce port le broker annonce `localhost:9092`, et le client essaie de se reconnecter à son propre conteneur (l'envoi bloque 60 s, la gateway renvoie 503).
- Spring Cloud Bus (rafraîchissement de configuration) passe toujours par RabbitMQ pour config-server, product et user ; il est désactivé dans order.

## Sécurité avec Keycloak

### Pourquoi un IAM ?
- **Authentification** : *qui je suis* (prouver son identité : login, mot de passe, MFA…).
- **Autorisation** : *ce que j'ai le droit de faire* (rôles, permissions).

Coder soi-même la gestion des comptes dans chaque application pose plusieurs problèmes :
- **travail répété** pour chaque application du périmètre ;
- **risques de sécurité** : hachage des mots de passe, limitation des tentatives de connexion, réinitialisation du mot de passe… chaque oubli est une faille ;
- **intégration** : chaque application a sa propre base de comptes, pas de connexion unique.

On délègue donc ce travail à un **IAM** (*Identity and Access Management*), qui gère login/logout, réinitialisation du mot de passe, rôles, et la connexion via Google, GitHub, Facebook… Exemples : **Keycloak** (open source, utilisé ici), **Auth0** et **Okta** (services commerciaux, Auth0 appartient à Okta).

### Keycloak : fonctionnalités et concepts
Fonctionnalités principales :
- **SSO** (*Single Sign-On*) : on se connecte une fois à Keycloak, et non à chaque application, puis on accède à toutes les applications de son périmètre ;
- **identity brokering / social login** : connexion via des fournisseurs d'identité externes (Google, GitHub…) en **OpenID Connect** ou **SAML 2.0** ;
- **user federation** : utiliser les comptes d'un annuaire existant **LDAP** ou **Active Directory**.

| Concept | Rôle |
|---|---|
| **server** | le serveur Keycloak : écrans de connexion, console d'administration, endpoints et API utilisés par les applications |
| **realm** | espace isolé (comme un *workspace*) : utilisateurs, clients et rôles d'un realm sont séparés des autres. Le realm `master` sert à administrer Keycloak, ce projet utilise `ecom-app` |
| **user** | un compte (client final, employé, administrateur…) |
| **client** | une application qui s'appuie sur Keycloak : API, application web, application mobile, script… |
| **role** | une permission (`admin`, `user`, `read`, `write`…), définie au niveau du realm (*realm role*) ou d'un client (*client role*) |
| **identity provider** | fournisseur d'identité externe (Google, GitHub…) |
| **protocole** | le langage entre Keycloak et les applications : **OIDC** ou **SAML** |

| | OIDC (OpenID Connect) | SAML 2.0 (*Security Assertion Markup Language*) |
|---|---|---|
| Base | couche d'identité au-dessus d'**OAuth 2.0** | **XML** |
| Jetons | **JWT** (access token, ID token) | assertions XML signées |
| Usage | applications modernes et mobiles : React, Angular, Node.js, Spring Boot… | applications d'entreprise ou historiques (Java EE, Salesforce…) |

Keycloak supporte les deux. Pour une application moderne ou mobile, on choisit **OIDC** (c'est le cas ici).

### OAuth 2.0 en bref
Avant OAuth, pour qu'une application tierce accède à vos données, il fallait lui donner votre mot de passe. **OAuth 2.0** (*Open Authorization*) est un protocole standard qui permet à une application d'accéder à des **ressources** au nom d'un utilisateur **sans connaître son mot de passe** : l'utilisateur consent, et l'application reçoit un **access token** limité dans le temps et dans ses droits. OAuth 2.0 gère l'autorisation ; **OIDC** y ajoute l'authentification (qui est l'utilisateur, via l'*ID token*). Le « Se connecter avec Google » repose sur OIDC.

| Rôle OAuth 2.0 | Définition |
|---|---|
| **Resource Owner** | l'utilisateur, propriétaire des données |
| **Client** | l'application (souvent tierce) qui veut accéder aux ressources au nom de l'utilisateur |
| **Authorization Server** | authentifie l'utilisateur, recueille son consentement et délivre les tokens (ici Keycloak) |
| **Resource Server** | l'API qui détient les données et vérifie le token (ici la gateway et user-service) |

Exemple : je veux que l'application *PrintMyPhotos* imprime mes photos stockées chez Google, sans lui donner mon mot de passe.
- Resource Owner : moi ;
- Client : *PrintMyPhotos* ;
- Authorization Server : le service de comptes Google, qui me demande de me connecter et de consentir ;
- Resource Server : l'API Google Photos, qui renvoie les photos à *PrintMyPhotos* sur présentation du token.

### Flux OAuth 2.0 (grant types)
**Authorization Code** : flux standard quand un **utilisateur** se connecte. Le client redirige l'utilisateur vers la page de connexion de Keycloak ; après connexion, Keycloak renvoie un **code d'autorisation** sur l'URL de redirection du client, qui l'échange contre les tokens sur le *token endpoint*.

Les URL utiles d'un realm (issuer, `authorization_endpoint`, `token_endpoint`, `jwks_uri`…) sont dans son document de découverte : *Realm settings* → lien **OpenID Endpoint Configuration** en bas de page, soit `http://localhost:8088/realms/ecom-app/.well-known/openid-configuration`. L'`issuer` est la valeur à mettre dans `spring.security.oauth2.resourceserver.jwt.issuer-uri`.

**PKCE** (*Proof Key for Code Exchange*) protège l'Authorization Code. Sans lui, une application malveillante qui intercepte l'URL de redirection peut voler le code et l'échanger contre un token à la place de l'utilisateur. PKCE remplace un secret fixe (impossible à cacher dans un frontend ou une application mobile) par un secret à usage unique :
1. avant d'ouvrir la page de connexion, le client génère une chaîne aléatoire, le `code_verifier`, et en calcule le hash, le `code_challenge` (SHA-256) ;
2. il n'envoie que le `code_challenge` avec la demande de connexion ;
3. lors de l'échange du code, il envoie le `code_verifier` d'origine ; Keycloak le hache et vérifie qu'il correspond au `code_challenge` reçu au début.

Un code intercepté est donc inutile sans le `code_verifier`, resté dans la mémoire de l'application légitime. C'est le flux du client `oauth2-pkce` (Postman, frontend). Pour un frontend React + Vite, la bibliothèque [`react-oauth2-code-pkce`](https://www.npmjs.com/package/react-oauth2-code-pkce) gère ce flux : `npm install react-oauth2-code-pkce`.

**Client Credentials** : communication **machine à machine**, sans utilisateur (un service qui en appelle un autre, un batch, un cron…). Le client s'authentifie avec son propre `client_id` et son `client_secret`. Dans Keycloak : client avec *Client authentication* **On** (client confidentiel, qui a un secret), capacité **Service accounts roles** cochée et *Standard flow* décoché. Obtenir un token :

```http
POST http://localhost:8088/realms/{realm}/protocol/openid-connect/token
Content-Type: application/x-www-form-urlencoded

grant_type=client_credentials&client_id=<client>&client_secret=<secret>&scope=openid email profile
```

La réponse contient l'`access_token`, à envoyer ensuite dans `Authorization: Bearer <token>`. Plutôt que de copier le token à la main, Postman peut le gérer (onglet *Authorization*, type OAuth 2.0, grant type *Client Credentials*, *Access Token URL* = le token endpoint) et le renouveler depuis son interface.

**Une application à la fois resource server et client** : un service appelé de l'extérieur avec un token (il le **valide** : rôle de resource server) peut lui-même appeler un autre service protégé (il **obtient** un token, par exemple en Client Credentials, ou transmet celui reçu : rôle de client). Un client OAuth2 « pur » (un batch, par exemple) ne fait qu'appeler des API : il n'expose pas d'endpoint protégé par token. Dans ce projet, order-service appelle user-service en **transmettant** le token reçu, et user-service est client de l'API d'administration de Keycloak (voir plus bas).

**Refresh token** : les access tokens ont une durée de vie courte (quelques minutes). Le refresh token, plus long, permet d'obtenir un nouvel access token sur le token endpoint (`grant_type=refresh_token`) sans que l'utilisateur se reconnecte.

### Principe dans ce projet
[Keycloak](https://www.keycloak.org/) est le serveur d'identité : il gère les comptes, la connexion et délivre les **tokens JWT**. Les services ne voient jamais de mot de passe ; ils vérifient seulement la signature et le contenu du token.

En général, on branche Keycloak sur la **gateway**, qui fait toutes les vérifications en amont : token valide, puis rôle requis par la route. Les services derrière restent simples. Ici :
- la **gateway** vérifie le token et les rôles de chaque route ;
- **user-service** vérifie aussi le token lui-même (sans contrôle de rôle), car il est joignable directement sur le port 8082 et crée des comptes Keycloak ;
- **product** et **order** ne vérifient rien : ils comptent sur la gateway. Dans Docker, leurs ports ne sont pas publiés : seuls la gateway et Keycloak sont joignables pour les clients.

```text
 client ──(1) connexion──► Keycloak :8088 ──(2) JWT──► client
 client ──(3) Authorization: Bearer <JWT>──► gateway :8080 ──► services
                                                │
                              vérifie la signature (clés publiques du realm)
                              et le rôle requis par la route
```

### Keycloak en local
Le service `keycloak` du `docker-compose.yaml` racine (image `quay.io/keycloak/keycloak`, mode `start-dev`) écoute sur **http://localhost:8088**. Le compte administrateur initial du realm `master` est lu dans le `.env` racine (`KC_BOOTSTRAP_ADMIN_USERNAME`, `KC_BOOTSTRAP_ADMIN_PASSWORD`, défaut de développement `admin`/`admin` si absents ; avant : écrit en clair dans le compose). Le realm **`ecom-app` est versionné** dans `keycloak/ecom-app-realm.json` (export `kc.sh export --realm ecom-app --users skip`, clés de signature retirées) et importé au démarrage (`start-dev --import-realm`) **seulement s'il n'existe pas** : sur un volume vide on retrouve le realm, le client `oauth2-pkce` et ses rôles `ORDER`, `PRODUCT`, `USER` ; Keycloak génère de nouvelles clés. Les **utilisateurs ne sont pas exportés** : recréer le compte d'administration utilisé par user-service (rôles `realm-management`) et les comptes de test. Pour mettre l'export à jour après un changement dans la console : `docker compose stop keycloak`, puis `MSYS_NO_PATHCONV=1 docker compose run --rm --no-deps -v "$(pwd -W)/keycloak:/tmp/export" keycloak export --dir /tmp/export --realm ecom-app --users skip` (Git Bash), retirer le bloc `org.keycloak.keys.KeyProvider` du fichier, `docker compose start keycloak`. Le compte admin du master n'est créé qu'au premier démarrage, volume vide : ensuite, changer le mot de passe dans la console (realm `master` → Users → admin → Credentials). La base de `start-dev` (realms, utilisateurs) est gardée dans le volume `keycloak_data` : elle survit à `docker compose up --force-recreate`, pas à `docker compose down -v`.

### Configuration du realm `ecom-app`
Tout se fait dans la console d'administration (http://localhost:8088, realm `ecom-app`).

| Client | Type | Rôle dans le projet |
|---|---|---|
| `oauth2-pkce` | public (pas de secret), Standard flow activé | **Connexion des clients finaux** (Authorization Code + PKCE). Porte les **rôles client** `USER`, `PRODUCT`, `ORDER` lus par la gateway. Valid redirect URIs : les URL de retour des outils utilisés (`https://oauth.pstmn.io/v1/callback` pour Postman, `http://localhost:5173` et `http://localhost:5173/*` pour un frontend Vite) ; Web origins : `http://localhost:5173`. |
| `admin-cli` | client fourni par Keycloak, public, Direct access grants activé | Utilisé **uniquement par user-service** pour obtenir un token d'administration. Ne sert jamais à la connexion d'un utilisateur (il n'a aucune redirect URI). |
| `realm-management` | client fourni par Keycloak | On ne s'y connecte pas : il **contient les rôles d'administration** (`manage-users`, `view-users`, `query-users`, `view-clients`…). |

Comptes :
- **les utilisateurs de l'application** reçoivent un rôle client de `oauth2-pkce` (Users → utilisateur → Role mapping → Assign role → *Filter by clients*). Ceux créés par l'application reçoivent `USER` automatiquement ;
- **le compte technique de user-service** (`KEYCLOAK_ADMIN_USERNAME` / `KEYCLOAK_ADMIN_PASSWORD`) reçoit les rôles `manage-users`, `view-users`, `query-users` et `view-clients` du client `realm-management`.

Client scopes (Clients → client → *Client scopes*), à garder en **Default** :
- `roles` : ajoute les rôles dans le token (`resource_access`, `realm_access`) ;
- `basic` : ajoute le claim `sub` (identifiant de l'utilisateur). Sans lui, l'API d'administration répond **401** au token de `admin-cli`.

### Rôles dans le token et accès aux endpoints
Keycloak place les rôles client dans le claim `resource_access` du token :

```json
{
  "iss": "http://localhost:8088/realms/ecom-app",
  "azp": "oauth2-pkce",
  "resource_access": {
    "oauth2-pkce": { "roles": ["USER", "ORDER"] }
  }
}
```

La gateway (`gateway/.../config/SecurityConfig`) récupère `resource_access.oauth2-pkce.roles` et les transforme en autorités Spring `ROLE_USER`, `ROLE_ORDER`… (aucun rôle si le claim manque). Elle vérifie le token avec les clés publiques du realm (`spring.security.oauth2.resourceserver.jwt.issuer-uri` dans `gateway.yml`), puis applique :

| Chemin | Accès |
|---|---|
| `POST /users` | public (inscription) |
| `/users/**` (autres méthodes) | rôle `USER` |
| `/products/**` | rôle `PRODUCT` |
| `/orders/**`, `/cart/**` | rôle `ORDER` |
| `/eureka/**` | public (tableau de bord Eureka) |
| tout autre chemin | token valide, sans rôle particulier |

Sans token ou avec un token invalide : **401** ; token valide sans le rôle requis : **403**.

user-service vérifie aussi le token (même `issuer-uri`) sur tout `/api/v1/**` sauf l'inscription, sans contrôle de rôle : order-service l'appelle avec le token de l'utilisateur (il transmet le header `Authorization` reçu), et cet utilisateur a `ORDER` mais pas forcément `USER`.

### Obtenir un token (Postman)
Onglet *Authorization* de la requête ou de la collection, type **OAuth 2.0**, puis *Get New Access Token* :

| Champ | Valeur |
|---|---|
| Grant type | Authorization Code (With PKCE) |
| Callback URL | `https://oauth.pstmn.io/v1/callback` (case *Authorize using browser* cochée) |
| Auth URL | `http://localhost:8088/realms/ecom-app/protocol/openid-connect/auth` |
| Access Token URL | `http://localhost:8088/realms/ecom-app/protocol/openid-connect/token` |
| Client ID | `oauth2-pkce` |
| Client Secret | vide |
| Code Challenge Method | SHA-256 |
| Scope | `openid` |

Si le Client ID est une variable (`{{client_id}}`), c'est sa **valeur courante** qui est utilisée. Pour vérifier le contenu d'un token sans l'envoyer sur un site externe : `cut -d. -f2 <<< "$TOKEN" | base64 -d` (il peut manquer un `=` de remplissage).

### API d'administration de Keycloak
Keycloak expose une API REST d'administration ([documentation](https://www.keycloak.org/docs-api/latest/rest-api/index.html)) : créer, lire, modifier des utilisateurs, leur assigner des rôles, etc. Il faut un token d'un compte qui a les **droits correspondants** (rôles `manage-users`, `view-users`… du client `realm-management`).

1. Obtenir un token d'administration :
   ```http
   POST http://localhost:8088/realms/ecom-app/protocol/openid-connect/token
   Content-Type: application/x-www-form-urlencoded

   grant_type=password&client_id=admin-cli&username=<compte technique>&password=<mot de passe>
   ```
   La réponse contient `access_token` et `expires_in` (en secondes).
2. Créer un utilisateur avec ce token :
   ```http
   POST http://localhost:8088/admin/realms/ecom-app/users
   Authorization: Bearer <access_token>
   Content-Type: application/json

   {
     "username": "usernew",
     "email": "usernew@email.com",
     "enabled": true,
     "firstName": "New First Name",
     "lastName": "New Last Name",
     "credentials": [{ "type": "password", "value": "<mot de passe>", "temporary": false }]
   }
   ```
   Réponse **201** sans corps : l'id du nouvel utilisateur est à la fin du header `Location` (`.../users/<id>`). **409** si le username ou l'email existe déjà.
3. Assigner un rôle. Keycloak distingue deux sortes de rôles, avec des endpoints différents :

   | Rôle | Défini sur | Lire le rôle | L'assigner à un utilisateur |
   |---|---|---|---|
   | **realm role** | le realm entier | `GET /admin/realms/{realm}/roles/{nom}` | `POST /admin/realms/{realm}/users/{id}/role-mappings/realm` |
   | **client role** | un client (ici `oauth2-pkce`) | `GET /admin/realms/{realm}/clients/{uuid-du-client}/roles/{nom}` | `POST /admin/realms/{realm}/users/{id}/role-mappings/clients/{uuid-du-client}` |

   Le corps de l'assignation est une **liste** de représentations de rôle, telles que renvoyées par la lecture. `{uuid-du-client}` est l'identifiant interne du client (visible dans l'URL de la console), pas son nom (`clientId`).

### Création d'un utilisateur dans l'application
Quand on crée un utilisateur avec `POST /api/v1/users`, user-service le crée **aussi dans Keycloak** (`user/.../service/KeycloakAdminService`, avec `RestClient`) :

1. token d'administration via `admin-cli` (gardé en cache jusqu'à son expiration, moins 10 s) ;
2. création du compte Keycloak à partir de `username`, `password`, `email`, `firstName`, `lastName` ;
3. assignation du rôle client `USER` de `oauth2-pkce` ;
4. enregistrement dans MongoDB avec le `keycloakId`.

Si Keycloak refuse l'étape 2, rien n'est enregistré. Si l'étape 3 ou 4 échoue, le compte Keycloak est supprimé, pour ne pas laisser de compte orphelin. `username` et `password` sont obligatoires à la création et ne sont jamais stockés dans MongoDB. Codes renvoyés : **409** username ou email déjà pris, **502** « Identity provider error » si Keycloak refuse l'appel (compte technique ou client mal configuré, détail dans les logs), **503** si Keycloak est injoignable.

Configuration : propriétés `keycloak.admin.*` et `keycloak.app.client.uid` dans `config-server/.../config/user-service.yml`, alimentées par les variables `KEYCLOAK_*` du `user/.env` (voir [Variables d'environnement](#variables-denvironnement)).

### Exporter et importer la configuration du realm
*Realm settings* → menu *Action* (en haut à droite) → **Partial export** produit un fichier JSON du realm, avec en option les groupes, les rôles et les clients. Les **utilisateurs ne sont pas exportés**, et les secrets des clients sont remplacés par `**********` : à ressaisir après import.

Pour réimporter : *Realm settings* → *Action* → **Partial import** sur un realm existant, ou création d'un realm à partir du fichier (*Create realm* → *Browse*). Keycloak peut aussi importer au démarrage les fichiers placés dans `/opt/keycloak/data/import` avec l'option `--import-realm`. Un export versionné dans le dépôt permettrait de recréer le realm après un `docker compose down -v`.

### Dépannage

| Symptôme | Cause probable |
|---|---|
| `Invalid parameter: redirect_uri` à la connexion | Le `client_id` envoyé n'est pas `oauth2-pkce` (souvent `admin-cli`), ou l'URL de retour n'est pas déclarée **exactement** dans les Valid redirect URIs du client. |
| `invalid_client` sur le token endpoint | `client_id` mal orthographié (`admin_cli` au lieu de `admin-cli`), ou client en *Client authentication: On* alors qu'aucun secret n'est envoyé. |
| 401 de l'API d'administration avec un token pourtant obtenu | Le token n'a pas de `sub` : ajouter le client scope `basic` (Default) au client `admin-cli`. |
| 403 de l'API d'administration | Le compte technique n'a pas les rôles `manage-users`, `view-users`… du client `realm-management` (à vérifier dans le **bon realm** et sur le **bon utilisateur**). |
| 404 sur `.../clients/{uuid}/roles/USER` | `KEYCLOAK_APP_CLIENT_UID` n'est pas l'UUID de `oauth2-pkce`, ou le client n'a pas de rôle `USER`. |
| 401 ou 403 de la gateway | Token absent ou expiré (401), ou rôle client manquant (403) : décoder le token et vérifier `resource_access.oauth2-pkce.roles`. |

## Observabilité

| Avant | Après |
|---|---|
| stack lancée à part depuis `loki/` (`cd loki && docker compose up -d`) | services intégrés au `docker-compose.yaml` racine, qui lit leurs fichiers dans `loki/` (`loki-config.yaml`, `alloy-local-config.yaml`, `prometheus.yml`, `datasources/`). `loki/docker-compose.yaml` est conservé, mais ne pas lancer les deux : mêmes ports (3000, 3100, 9090, 9411) |
| gateway nginx de Loki nommée `gateway` | renommée `loki-gateway`, pour ne pas la confondre avec la gateway Spring (Alloy et la datasource Grafana pointent sur `http://loki-gateway:3100`) |

| Outil | URL | Rôle |
|---|---|---|
| Grafana | http://localhost:3000 | Tableaux de bord (accès anonyme admin) |
| Prometheus | http://localhost:9090 | Métriques (`/actuator/prometheus` de product, user et order, toutes les 3 s, sur `host.docker.internal:8081-8083` pour les services lancés depuis l'IDE et `product:8081`, `user:8082`, `order:8083` pour les conteneurs ; notification sur `host.docker.internal:8086` / `notification:8086`, Prometheus étant aussi sur `ms_network`) : la cible qui ne tourne pas apparaît DOWN dans Status > Targets |
| Loki (gateway) | http://localhost:3100 | Logs, stockage `filesystem` (volume `loki-data`) |
| Alloy | http://localhost:12345 | Collecte des logs (fichiers `logs/*.log` + conteneurs Docker) → Loki (tenant `tenant1`) |
| Zipkin | http://localhost:9411 | Traces distribuées |

- **Logs** : product, user et order écrivent `logs/<nom applicatif>.log` (relatif au répertoire de lancement) avec rotation par taille et par date (le motif d'archive doit contenir `%i`). Dans Docker, pas de fichier : les services écrivent des **logs JSON** (format ECS, avec `traceId`/`spanId`) sur la sortie standard (`logging.structured.format.console: ecs` dans les `*-docker.yml` et `notification/application-docker.yaml`), lus par Alloy par le socket Docker. Avant : fichier `logs/` dans le conteneur, monté nulle part et perdu à chaque recréation.
![Logging : SLF4J, Logback et sortie des logs](images/img.png)
- **Grafana** : datasources Loki, Prometheus et Zipkin provisionnées depuis `loki/datasources/datasources.yml` (uid fixes `prometheus` et `zipkin`). Les dashboards sont importés depuis l'interface et conservés dans le volume `grafana-data`. Pour un dashboard grafana.com (ex. 4701 « JVM (Micrometer) »), remplacer `${DS_PROMETHEUS}` par `prometheus` dans le JSON Model si l'import ne demande pas la datasource.
- **Traces** : échantillonnage à 100 % dans les quatre applications (gateway, product, user, order ; notification n'est pas tracé), envoi vers Zipkin (`http://localhost:9411/api/v2/spans` par défaut, `http://zipkin:9411/...` en profil `docker`). La gateway doit elle aussi être à 100 % : sa décision d'échantillonnage est propagée aux services en aval (avec le défaut de 10 %, 9 requêtes sur 10 passées par la gateway ne seraient tracées nulle part). Dans Zipkin, filtrer par service ou par nom de span.
- **Bruit exclu du tracing** (`config/ObservationConfig` dans chaque application) :
  - les requêtes `/actuator/**` (Prometheus les appelle toutes les 3 s) ;
  - les observations Spring Security sans vraie requête parente (sinon chaque appel actuator exclu laisserait deux traces orphelines « security filterchain ») ;
  - les appels du client Eureka au serveur (`/eureka/**` : heartbeat et récupération du registre toutes les 30 s), y compris depuis la gateway.
- le tracing permet d'afficher chaque requete d'un workflow dans des microservices pour savoir quel service fait quoi : span id execution du microservice - trace id execution de toute la requete
  ![Exemple de trace : un trace ID, un span par service](images/img_3.png)
- Les appels order → product/user sont dans la même trace que la requête d'origine : le builder `RestClient` load-balancé (`order/config/ObservatoryConfiguration`) reçoit l'`ObservationRegistry`, chaque appel devient un span client enfant et les en-têtes de trace sont propagés. Exemple pour `POST /api/v1/orders` : span serveur order → span client `GET /api/v1/users/{id}` → span serveur user-service.

## Dockerisation des services

Trois façons de construire l'image Docker d'un service Spring Boot ont été utilisées dans ce projet, dans cet ordre :
1. un **Dockerfile** écrit à la main ;
2. les **Cloud Native Buildpacks** (`spring-boot:build-image`) ;
3. **Jib** (plugin Maven de Google) — **méthode active** : le `docker-compose.yaml` utilise les images `soffiane/<module>`.

![Quelle approche choisir : Dockerfile, Buildpacks ou Jib](images/3%20approches%20dockerisation.png)
![Comparaison Cloud Native Buildpacks, Dockerfile, source-to-image, Jib et ko](images/buildpacks%20vs%20docker%20vs%20jib.png)

| Approche | Avantages | Inconvénients |
|---|---|---|
| Dockerfile | Contrôle total des couches et de l'image, fonctionne partout (CI/CD, Kubernetes) | Tout est à gérer : image de base, JDK, couches, utilisateur… ; il faut reconstruire le jar puis l'image à chaque changement |
| Buildpacks | Pas de Dockerfile, choisit le bon JDK, suit les bonnes pratiques Spring Boot, cache des couches | Peu personnalisable, builds plus longs, image sans shell ni outils (wget/curl) |
| Jib | Pas de Dockerfile ni de démon Docker, builds rapides et reproductibles, push direct vers un registry, adapté au CI/CD | Configuration dans le pom, JVM uniquement (Java, Kotlin), peu adapté si l'on veut des couches sur mesure |

### Notion de couche (layer)
Une image Docker est un empilement de **couches en lecture seule**. Chaque instruction du Dockerfile ajoute une étape ; celles qui touchent au système de fichiers (`COPY`, `ADD`, `RUN`) créent une couche qui ne contient que les différences avec la précédente.

- **Cache de build** : si une instruction et ses fichiers n'ont pas changé, Docker réutilise la couche existante. Dès qu'une étape change, toutes les suivantes sont réexécutées : après une recompilation du jar, Docker repart du `COPY` du jar, `FROM` et les étapes précédentes restent en cache.
- **Partage** : dix applications basées sur la même image de base ne stockent ses couches qu'une fois sur le disque.
- **Transferts réduits** : `docker push` / `docker pull` n'envoient que les couches manquantes.

Limite d'un Dockerfile simple : le jar contient le code (quelques Ko ou Mo) **et** toutes les dépendances (souvent des dizaines de Mo). Modifier une ligne de code recrée et renvoie toute la couche. Règle : ce qui change rarement en haut, ce qui change souvent en bas. Spring Boot (2.3+) sait découper le jar en couches (dépendances, loader, ressources, code) ; Buildpacks et Jib font ce découpage automatiquement.

### Méthode 1 : Dockerfile
Chaque module a son `Dockerfile` (exemple `config-server/Dockerfile`) :
```dockerfile
FROM eclipse-temurin:21-jdk-ubi9-minimal
# utilisateur non root ; logs/ est le seul répertoire inscriptible
RUN groupadd --system --gid 1001 app \
    && useradd --system --uid 1001 --gid app --create-home app \
    && mkdir -p /app/logs && chown app:app /app/logs
WORKDIR /app
COPY target/config-server-0.0.1-SNAPSHOT.jar config-server.jar
USER app
EXPOSE 8888
ENTRYPOINT ["java", "-jar", "config-server.jar"]
```
Étapes, depuis la racine du projet :
```bash
cd config-server && ./mvnw clean package -DskipTests && cd ..   # 1. générer le jar
docker build -t config-server ./config-server                    # 2. construire l'image (nom, dossier du Dockerfile)
docker run --env-file config-server/.env -d --name config-server -p 8888:8888 config-server   # 3. lancer
```
À chaque changement de code : reconstruire le jar, puis l'image, puis relancer le conteneur. Pour ne pas le faire module par module, `deploy/docker/build-projects.sh` construit tous les jars puis lance `docker compose build`.

Dans le `docker-compose.yaml`, le service pointe vers le dossier du Dockerfile avec `build:` (lignes aujourd'hui commentées, remplacées par `image:`) :
```yaml
  config-server:
    build: ./config-server
    ports:
      - "8888:8888"
    networks:
      - ms_network
```

### Méthode 2 : Cloud Native Buildpacks
Depuis Spring Boot 2.3, le plugin Maven génère une image **sans Dockerfile** : les buildpacks Paketo détectent une application Java, ajoutent le JDK adapté et découpent le jar en couches.

![Avantages des buildpacks Spring Boot](images/spring%20boot%20buildpacks.png)

```bash
mvn spring-boot:build-image -DskipTests                                         # nom de l'image pris dans le pom (<imageName>)
mvn spring-boot:build-image -Dspring-boot.build-image.imageName=<image-name>    # nom passé en ligne de commande
docker run -d -p 8080:8080 <image-name>
```
Configuration dans le `spring-boot-maven-plugin` (chaque pom déclare au moins `<imageName>`) :
```xml
<configuration>
    <imageName>config-server</imageName>
    <!-- optionnel : builder, variables passées aux buildpacks, push vers un registry -->
    <image>
        <builder>paketobuildpacks/builder-noble-java-tiny</builder>
        <env>
            <BP_JVM_VERSION>21</BP_JVM_VERSION>
        </env>
        <publish>true</publish>
    </image>
    <docker>
        <publishRegistry>
            <username>${env.DOCKER_USERNAME}</username>
            <password>${env.DOCKER_TOKEN}</password>
        </publishRegistry>
    </docker>
</configuration>
```
Ne jamais écrire un mot de passe en clair dans le pom : passer par des variables d'environnement (comme ci-dessus) ou un jeton d'accès.

Le script `deploy/docker/build-images-buildpacks.sh` construit les images des 7 modules. Le compose utilise alors l'image au lieu du Dockerfile : `build:` est commenté et remplacé par `image:` :
```yaml
  config-server:
    #build: ./config-server
    image: config-server
```
Particularité rencontrée : une image buildpacks **n'a ni shell ni wget/curl**, donc un healthcheck `wget` échoue (`exec: "wget": executable file not found`) et les services qui attendent `service_healthy` ne démarrent jamais. config-server et eureka ajoutent le buildpack `paketobuildpacks/health-checker` (`BP_HEALTH_CHECKER_ENABLED=true`) qui fournit `/workspace/health-check`, piloté par les variables `THC_PORT` / `THC_PATH` (configuration conservée en commentaire dans le compose).

### Méthode 3 : Jib (méthode active)
Outil de Google qui construit l'image directement depuis le build Maven/Gradle :
- pas de Dockerfile ;
- builds rapides et **reproductibles** (date de création fixe : `docker images` affiche « 57 years ago », c'est normal) ;
- pas besoin de démon Docker pour construire et pousser ;
- push direct vers un registry (Docker Hub, GCR, ECR…) ;
- adapté aux CI (GitHub Actions, GitLab, Jenkins…) ;
- JVM uniquement (Java, Kotlin).

![Jib et Buildpacks comparés](images/jib%20vs%20buildpacks.png)

Configuration (chaque pom) :
```xml
<plugin>
    <groupId>com.google.cloud.tools</groupId>
    <artifactId>jib-maven-plugin</artifactId>
    <!-- >= 3.4.0 : 3.3.x embarque un ASM qui ne lit pas les classes Java 21 (major version 65) -->
    <version>3.5.4</version>
    <configuration>
        <from>
            <image>eclipse-temurin:21-jre-noble</image>
        </from>
        <to>
            <!-- <identifiant-docker-hub>/<nom-image> -->
            <image>soffiane/config-server</image>
        </to>
        <!-- options possibles :
        <container>
            <ports><port>8888</port></ports>
            <environment><SPRING_PROFILES_ACTIVE>docker</SPRING_PROFILES_ACTIVE></environment>
        </container>
        image de base prise dans le Docker local : <from><image>docker://eclipse-temurin:21-jre</image></from>
        -->
    </configuration>
</plugin>
```
Avec Jib 3.3.x, le build échoue sur `Unsupported class file major version 65` même avec une image de base Java 21 : c'est la bibliothèque ASM du plugin qui ne lit pas les classes Java 21. Il faut la version 3.4.0 ou plus.

![Commandes Jib](images/commandes%20jib.png)

| Commande | Effet | Quand l'utiliser |
|---|---|---|
| `./mvnw compile jib:dockerBuild` | Construit l'image et la charge dans le Docker local, sans push | Tester en local, `docker run` ou `docker compose` juste après |
| `./mvnw clean compile jib:dockerBuild` | Idem après nettoyage de `target/` et compilation complète | Build propre |
| `./mvnw compile jib:build` | Construit et **pousse** vers le registry, sans démon Docker | CI, publication sur Docker Hub |
| `./mvnw compile jib:buildTar` | Produit `target/jib-image.tar` | Transfert ou stockage hors ligne, puis `docker load -i target/jib-image.tar` |
| `-Dimage=<registry>/<image>:<tag>` | Remplace le nom d'image du pom | Nom ou registry ponctuel |

`deploy/docker/build-images-jib.sh` construit les 7 images (`jib:dockerBuild` ; `JIB_GOAL=build deploy/docker/build-images-jib.sh` pour les pousser).

**Push vers Docker Hub (`jib:build`)** : Jib lit les identifiants du gestionnaire de Docker Desktop. Une connexion Docker Desktop par le navigateur y laisse un jeton de courte durée que Jib ne sait pas renouveler : le build échoue en `401 Unauthorized … incorrect username or password`, même pour télécharger l'image de base publique. Se connecter avec un jeton d'accès personnel :
1. sur hub.docker.com : *Account settings* → *Personal access tokens* → *Generate new token*, permission **Read & Write** ;
2. `docker logout` puis `docker login -u <identifiant-docker-hub>` (l'identifiant, pas l'email) et coller le jeton comme mot de passe ;
3. relancer `./mvnw -DskipTests compile jib:build`.

L'image de base `eclipse-temurin:21-jre-noble` contient `wget` et `curl` : les healthchecks de config-server et eureka sont `wget -q --spider http://localhost:<port>/actuator/health`.

Healthcheck de config-server dans le compose (même principe pour eureka sur 8761) :
```yaml
    # Avant (image buildpacks : ni shell ni wget, binaire fourni par le buildpack health-checker) — conservé en commentaire
    environment:
      #- THC_PORT=8888
      #- THC_PATH=/actuator/health
    healthcheck:
      #test: ["CMD", "/workspace/health-check"]
    # Après (image Jib, base Temurin avec wget)
      test: ["CMD", "wget", "-q", "--spider", "http://localhost:8888/actuator/health"]
      interval: 5s
      timeout: 5s
      retries: 12
```

### Configuration des services dans Docker
- Chaque service tourne dans son conteneur et appelle les autres **par leur nom de service** (`config-server:8888`, `eureka:8761`, `keycloak:8080`, `kafka:29092`, `zipkin:9411`, `redis`), à condition d'être sur le même réseau Docker (`ms_network`). Dans un conteneur, `localhost` désigne le conteneur lui-même.
- Une configuration propre à Docker remplace les références à `localhost` : fichiers `config-server/src/main/resources/config/<application>-docker.yml` (profil `docker`), montés dans le config-server — un changement ne demande qu'un redémarrage du service, pas de rebuild.
- Le `.env` est placé à côté du `docker-compose.yaml` et ses variables sont injectées dans la section `environment` :
  ```yaml
    config-server:
      image: soffiane/config-server
      ports:
        - "8888:8888"
      environment:
        - RABBITMQ_HOST=${RABBITMQ_HOST}
        - RABBITMQ_PORT=${RABBITMQ_PORT}
        - RABBITMQ_USERNAME=${RABBITMQ_USERNAME}
        - RABBITMQ_PASSWORD=${RABBITMQ_PASSWORD}
        - RABBITMQ_VIRTUAL_HOST=${RABBITMQ_VIRTUAL_HOST}
      networks:
        - ms_network
  ```
- **Keycloak et `iss`** : les tokens sont obtenus depuis l'hôte, leur `iss` vaut donc `http://localhost:8088/realms/ecom-app`. La gateway (et user-service) gardent cette URL comme `issuer-uri` (sinon 401) et lisent les clés par le réseau Docker :
  ```yaml
    security:
      oauth2:
        resourceserver:
          jwt:
            # iss des tokens = URL vue par le client (Postman, navigateur), pas l'hôte Docker interne
            issuer-uri: http://localhost:8088/realms/ecom-app
            # clés publiques lues par le réseau Docker ; avec jwk-set-uri, pas d'appel de découverte sur issuer-uri
            jwk-set-uri: http://keycloak:8080/realms/ecom-app/protocol/openid-connect/certs
  ```
- **Zipkin** : sous Spring Boot 4, l'ancienne clé n'est plus lue (aucune erreur) et les traces partent vers `localhost:9411`, c'est-à-dire le conteneur lui-même. Le service `zipkin` doit aussi être sur `ms_network` (services) en plus de `loki` (Grafana). Dans les `*-docker.yml` de gateway, order, product et user :
  ```yaml
  # Avant (clé Spring Boot 3, ignorée en Boot 4)
  management:
    zipkin:
      tracing:
        endpoint: ${ZIPKIN_URL:http://zipkin:9411/api/v2/spans}
  # Après
  management:
    tracing:
      export:
        zipkin:
          endpoint: ${ZIPKIN_URL:http://zipkin:9411/api/v2/spans}
  ```
- **Loki / Alloy** : les fichiers de configuration sont lus dans `loki/`, et la gateway nginx de Loki s'appelle `loki-gateway` pour ne pas la confondre avec la gateway Spring.
- Les ports de product, user, order et notification sont **commentés** dans le compose : ces services ne sont joignables que par la gateway (port 8080).

### Actuator et healthchecks

| Avant | Après (anciens réglages conservés en commentaire) |
|---|---|
| `management.endpoints.web.exposure.include: "*"` : tous les endpoints exposés (dont `heapdump`, `env`), en `permitAll` | product, user : `health,info,prometheus` ; order : `+ refresh` (`@RefreshScope` de `/message`) ; config-server : `health,info,refresh,busrefresh` ; gateway : `health` (défaut) |
| `management.endpoint.shutdown.access: unrestricted` : un `POST /actuator/shutdown` arrêtait product, user ou order | `shutdown` désactivé |
| healthcheck Docker seulement sur config-server et eureka | probes activées (`management.endpoint.health.probes.enabled`) et healthcheck `wget …/actuator/health/readiness` sur gateway, product, user et order. La gateway laisse passer `/actuator/health/liveness` et `/readiness` sans token (statut seul) ; `/actuator/health` complet y exige un token |

L'arrêt propre (*graceful shutdown* : fin des requêtes en cours avant l'arrêt) est le comportement par défaut de Spring Boot depuis la 3.4 : rien à configurer. notification n'a ni actuator ni serveur web, donc pas de healthcheck.

### Commandes Docker utiles
```bash
docker compose up -d --build          # (re)construit les images avec build: puis lance
docker compose up -d                  # lance avec les images existantes (Buildpacks / Jib)
docker compose restart <service>      # redémarre (ex. après modification d'un *-docker.yml)
docker ps -a                          # tous les conteneurs, arrêtés compris
docker stop <conteneur> && docker rm <conteneur>
docker rm -f $(docker ps -q)          # supprime de force tous les conteneurs en cours ($(...) : sortie passée en argument)
```
`docker system prune -a --volumes --force` supprime les conteneurs arrêtés, réseaux et images inutilisés, le cache de build (`-a` : toutes les images non utilisées par un conteneur) **et les volumes** (`--volumes` : bases PostgreSQL, Keycloak, Grafana…), sans confirmation (`--force`). À éviter sauf remise à zéro voulue ; voir l'annexe pour un nettoyage sans perte de données.

## CI/CD : Jenkins, SonarQube, Jib, ArgoCD, Kubernetes

Chaîne locale qui n'utilise que Docker Desktop (rien d'autre à installer) :

```
push GitHub ─(Poll SCM 2 min)─> Jenkins : 1 checkout → 2 build → 3 tests → 4 SonarQube (quality gate) → 5 image Jib <module>:<sha>
                                   │
                                   ├─ 6 commit du tag dans deploy/k8s/test ──> ArgoCD ──> namespace ecom-test (bases jetables)
                                   ├─ 7 Newman (collection acceptance/) sur la gateway de test (localhost:18080)
                                   ├─ 8 commit du tag dans deploy/k8s/apps ──> ArgoCD ──> namespace ecom (« production »)
                                   └─ mail (Mailpit) succès / échec
```

| Fichier | Rôle |
|---|---|
| `deploy/cicd/docker-compose.yaml` | Jenkins (8090), SonarQube (9000), Mailpit (SMTP 1025, boîte web 8025) |
| `deploy/cicd/jenkins/` | image Jenkins : JDK 21, client Docker (Testcontainers, Newman), CLI ArgoCD, plugins (`plugins.txt`), script de configuration `init.groovy.d/` |
| `Jenkinsfile` | pipeline en 8 stages (ci-dessous) + mail |
| `acceptance/ecom.postman_collection.json` | tests d'acceptation Newman (aussi utilisable dans Postman) |
| `deploy/k8s/test/` | environnement `ecom-test` : mêmes manifests que `infra/` et `apps/` + PostgreSQL et MongoDB jetables + job de comptes Keycloak |
| `deploy/k8s/infra/` | Kafka, kafka-ui, Redis, RabbitMQ, Keycloak, Zipkin, Loki (mono-binaire), Prometheus, Grafana, Alloy |
| `deploy/k8s/apps/` | les 7 services (Deployment + Service) ; `kustomization.yaml` porte le tag déployé |
| `deploy/k8s/argocd/` | trois `Application` ArgoCD (`ecom-infra`, `ecom-apps`, `ecom-test`), patchs `argocd-cm` / `argocd-rbac-cm` (compte `jenkins`), Service `argocd-server-external` (localhost:9443) |

Choix qui évitent de réécrire la configuration :
- **Mêmes noms de Service que dans le compose** (`config-server`, `eureka`, `kafka:29092`, `redis`, `keycloak:8080`, `zipkin`, `loki-gateway`) : les pods tournent avec le profil `docker` et lisent les `*-docker.yml` existants sans modification.
- **Les Services `LoadBalancer` de Docker Desktop écoutent sur localhost** : gateway 8080, Keycloak 8088 (l'`iss` des jetons reste `http://localhost:8088/...`), Grafana 3000, kafka-ui 8087, Eureka 8761, Zipkin 9411, Prometheus 9090. ⇒ **arrêter le compose racine** (`docker compose down`) avant de lancer le cluster : mêmes ports.
- Les fichiers de configuration sont lus **à leur place** par Kustomize (`configMapGenerator`) : `config-server/src/main/resources/config/` (monté sur `/config` comme dans le compose), `keycloak/ecom-app-realm.json`, `loki/prometheus.yml`, `loki/datasources/`.
- `enableServiceLinks: false` sur tous les pods : sinon Kubernetes injecte des variables `<SERVICE>_PORT=tcp://…` (`RABBITMQ_PORT`, `KAFKA_PORT`…) qui écrasent ou cassent la configuration.
- `EUREKA_INSTANCE_PREFER_IP_ADDRESS=true` sur gateway, product, user, order : le nom d'un pod n'est pas résolvable par DNS, un enregistrement par nom donne `UnknownHostException` (500) sur toutes les routes de la gateway.
- Un `initContainer` attend `config-server`, et gateway, product, user et order ont `SPRING_CONFIG_IMPORT=configserver:http://config-server:8888` (import **obligatoire**) : pendant un déploiement, l'initContainer peut encore voir l'ancien config-server en cours d'arrêt ; avec l'import `optional:` des `application*.yaml`, la gateway démarrait alors sans sa configuration (500 sur toutes les routes, tout en se déclarant prête). Désormais le pod s'arrête et Kubernetes le redémarre.

### Comprendre les fichiers (pour débuter)

Cette partie explique, sans prérequis, ce que contient chaque fichier de configuration et comment ils s'enchaînent. Le fil conducteur : **Git est la source de vérité**. Jenkins construit et teste, puis écrit dans Git quelle version déployer ; ArgoCD lit Git et fait en sorte que Kubernetes ressemble exactement à ce qui y est écrit.

#### Kubernetes : le vocabulaire
Kubernetes fait tourner des conteneurs Docker et les maintient dans l'état décrit par des fichiers YAML appelés **manifests**. On ne lui dit pas « lance ce conteneur » mais « je veux qu'il y ait ceci » : il crée, redémarre ou remplace ce qu'il faut pour y arriver.

| Terme | En clair | Dans ce projet |
|---|---|---|
| **Cluster / nœud** | l'ensemble des machines gérées par Kubernetes ; ici une seule, créée par Docker Desktop | contexte `docker-desktop` |
| **Namespace** | un « dossier » qui isole des ressources ; deux objets de même nom peuvent exister dans deux namespaces | `ecom` (prod), `ecom-test` (test), `argocd` |
| **Pod** | un ou plusieurs conteneurs lancés ensemble ; c'est l'équivalent d'un conteneur du compose. Jetable : Kubernetes le remplace au besoin (nouvelle IP, nouveau nom) | `product-7ff5bf4f5f-lst6b` |
| **Deployment** | « je veux N pods de cette image » ; lors d'un changement d'image, il crée les nouveaux pods puis supprime les anciens (*rolling update*) | les 7 services, Redis, Zipkin… |
| **StatefulSet** | comme un Deployment, mais pour ce qui garde des données : nom stable (`kafka-0`) et disque attaché | Kafka, Keycloak, Loki, Grafana |
| **Service** | un nom DNS et une adresse stables devant des pods qui changent. `ClusterIP` : joignable seulement dans le cluster ; `LoadBalancer` : publié sur `localhost:<port>` par Docker Desktop | `product:8081` (ClusterIP), gateway `localhost:8080` (LoadBalancer) |
| **ConfigMap** | des fichiers ou valeurs de configuration montés dans un pod | les `*.yml` du config-server, le realm Keycloak |
| **Secret** | comme un ConfigMap, pour les mots de passe ; **créé à la main, jamais dans Git** | `ecom-env` (dans chaque namespace) |
| **PVC** (*PersistentVolumeClaim*) | un disque qui survit au redémarrage du pod ; `emptyDir` au contraire est effacé avec le pod | données Kafka / Keycloak (PVC), bases de test (emptyDir) |
| **Job** | un pod qui s'exécute une fois jusqu'au bout, puis s'arrête | `keycloak-setup` (comptes de test) |
| **Sondes** (*probes*) | questions posées régulièrement au conteneur : `startupProbe` « as-tu fini de démarrer ? », `readinessProbe` « peux-tu recevoir du trafic ? », `livenessProbe` « es-tu encore vivant ? » (non → redémarrage) | `/actuator/health/readiness` et `/liveness` de Spring Boot |
| **initContainer** | un conteneur qui doit se terminer avant que le vrai démarre | `wait-config-server` |

#### Un manifest, ligne par ligne (`deploy/k8s/apps/product.yaml`, raccourci)
```yaml
apiVersion: apps/v1
kind: Deployment                 # « je veux des pods de product »
metadata:
  name: product
spec:
  selector:
    matchLabels: { app: product }          # les pods que ce Deployment gère = ceux qui ont l'étiquette app=product
  template:                                # modèle de chaque pod
    metadata:
      labels: { app: product }             # l'étiquette posée sur les pods (le Service s'en sert aussi)
    spec:
      enableServiceLinks: false            # pas de variables RABBITMQ_PORT=tcp://… ajoutées par Kubernetes
      initContainers:                      # attend que config-server réponde avant de démarrer product
        - name: wait-config-server
          image: busybox
          command: [sh, -c, "until wget -q --spider http://config-server:8888/actuator/health; do sleep 3; done"]
      containers:
        - name: product
          image: soffiane/product          # le tag (46acfd1…) est ajouté par kustomization.yaml, voir plus bas
          ports:
            - containerPort: 8081
          env:                             # variables d'environnement, comme environment: dans le compose
            - { name: SPRING_PROFILES_ACTIVE, value: "docker" }   # réutilise product-service-docker.yml
            - { name: SPRING_CONFIG_IMPORT, value: "configserver:http://config-server:8888" }  # config obligatoire
            - { name: EUREKA_INSTANCE_PREFER_IP_ADDRESS, value: "true" }   # s'enregistrer dans Eureka par IP
            - name: POSTGRES_URL                                  # valeur lue dans le Secret ecom-env,
              valueFrom: { secretKeyRef: { name: ecom-env, key: POSTGRES_PRODUCT_URL } }   # clé POSTGRES_PRODUCT_URL
          resources:
            limits: { memory: 768Mi }      # au-delà, Kubernetes tue le conteneur (OOM) et le relance
          readinessProbe:                  # tant que ça ne répond pas 200, aucun trafic n'est envoyé au pod
            httpGet: { path: /actuator/health/readiness, port: 8081 }
---                                        # deuxième objet dans le même fichier
apiVersion: v1
kind: Service                              # le nom « product » joignable par les autres pods
metadata:
  name: product
spec:
  type: ClusterIP                          # interne au cluster (pas publié sur localhost)
  selector: { app: product }               # envoie le trafic aux pods étiquetés app=product
  ports:
    - { port: 8081 }
```
Le même schéma se répète pour chaque service ; seuls le nom, le port et les variables changent. Comparer avec la section `product:` du `docker-compose.yaml` racine est le meilleur moyen de lire ces fichiers : `image`, `environment`, `ports`, `healthcheck`, `depends_on` et `mem_limit` y ont chacun leur équivalent.

#### Kustomize : assembler les manifests (`kustomization.yaml`)
Kustomize est intégré à `kubectl` et à ArgoCD. Un dossier qui contient un `kustomization.yaml` devient un ensemble qu'on applique d'un coup (`kubectl kustomize <dossier> | kubectl apply -f -`).

| Champ | Rôle | Exemple |
|---|---|---|
| `namespace` | range tous les objets dans ce namespace | `ecom`, `ecom-test` |
| `resources` | la liste des manifests à inclure | `product.yaml`, `../infra/kafka.yaml` |
| `configMapGenerator` | fabrique un ConfigMap à partir de fichiers du dépôt ; son nom reçoit un suffixe calculé sur le contenu (`config-server-config-6h9m447mbd`), donc modifier un fichier remplace le ConfigMap et **redémarre** les pods qui l'utilisent | les 8 `*.yml` du config-server |
| `patches` | modifications appliquées par-dessus les manifests, sans les recopier | en test : Services en ClusterIP, gateway sur 18080 |
| `images` + `newTag` | le tag d'image à utiliser pour chaque image, **la seule ligne que Jenkins modifie** (sur la branche `deploy` : sur master, ce tag ne bouge pas) | `soffiane/product` → `46acfd1` |

Les trois dossiers :
- `deploy/k8s/infra/` : Kafka, Redis, RabbitMQ, Keycloak, observabilité (namespace `ecom`) ;
- `deploy/k8s/apps/` : les 7 services de prod (namespace `ecom`) ;
- `deploy/k8s/test/` : **ne recopie rien**, il liste les fichiers de `infra/` et `apps/` et leur applique des patches (ports, Keycloak, RabbitMQ) ; il ajoute PostgreSQL, MongoDB et le job `keycloak-setup`. Modifier `apps/product.yaml` change donc la prod **et** le test.

#### ArgoCD : Git → Kubernetes (`deploy/k8s/argocd/`)
ArgoCD tourne dans le cluster (namespace `argocd`) et compare en permanence le dépôt GitHub au cluster. Chaque **Application** relie un dossier du dépôt à un namespace :

```yaml
kind: Application
metadata:
  name: ecom-apps                # nom affiché dans l'interface (https://localhost:9443)
spec:
  source:
    repoURL: https://github.com/soffiane/ecom-microservices.git
    targetRevision: deploy       # la branche suivie (écrite par le pipeline, pas master)
    path: deploy/k8s/apps        # le dossier (avec son kustomization.yaml)
  destination:
    namespace: ecom              # où déployer
  syncPolicy:
    automated:                   # déploie tout seul dès que Git change (vérifie toutes les 3 min)
      prune: true                # supprime du cluster ce qui a été retiré de Git
      selfHeal: true             # annule les modifications faites à la main avec kubectl
```
- *Synced* = le cluster correspond à Git ; *Healthy* = tous les pods sont prêts.
- Conséquence de `selfHeal` : **toute modification passe par un commit**. Un `kubectl edit` est annulé en quelques secondes.
- Les Secrets ne sont pas dans Git : ArgoCD ne les gère pas et ne les supprime jamais.
- `keycloak-setup.yaml` porte l'annotation `argocd.argoproj.io/hook: PostSync` : ArgoCD relance ce job après chaque synchronisation réussie.
- Les fichiers `argocd-cm-patch.yaml` et `argocd-rbac-cm-patch.yaml` modifient la configuration d'ArgoCD lui-même (lecture des fichiers hors de `deploy/k8s`, compte `jenkins` limité à `get` et `sync`) ; `argocd-server-lb.yaml` publie son interface sur localhost:9443.

#### Jenkins : le `Jenkinsfile`
Le `Jenkinsfile` à la racine décrit le pipeline ; Jenkins le relit à chaque build depuis GitHub (le modifier = commit + push).

```groovy
pipeline {
    agent any                                  // où exécuter : ici dans le conteneur Jenkins lui-même
    options { disableConcurrentBuilds() }      // un seul build à la fois
    triggers { pollSCM('H/2 * * * *') }        // regarde GitHub toutes les 2 minutes
    stages {
        stage('3. Tests') {                    // une colonne dans l'interface de Jenkins
            when { environment name: 'SKIP_CI', value: 'false' }   // stage sauté pour les commits [skip ci]
            steps { sh 'sh ./mvnw -B verify' } // commandes shell
            post { always { junit '...' } }    // publié même en cas d'échec
        }
    }
    post { always { emailext(...) } }          // après tous les stages : le mail
}
```
- Un stage en échec arrête le pipeline : les suivants sont marqués *skipped* (c'est ce qui protège la prod si Newman échoue).
- **Credentials** (Manage Jenkins → Credentials) : les secrets que le pipeline utilise, jamais écrits dans le `Jenkinsfile`. `withCredentials([...]) { ... }` les expose en variables d'environnement le temps d'un bloc, et Jenkins les remplace par `****` dans le journal.

  | ID | Type | Sert à | Créé par |
  |---|---|---|---|
  | `dockerhub` | identifiant + jeton | pousser les images (stage 5) | toi |
  | `github` | identifiant + jeton *fine-grained* (Contents: Read and write) | pousser les commits de déploiement (stages 6 et 8) | toi |
  | `sonar-token` | texte secret | analyse SonarQube (stage 4) | script |
  | `argocd-token` | texte secret | attendre ArgoCD (stages 6 et 8) | script |
  | `acceptance-password` | texte secret | compte Keycloak de Newman (stage 7) | script |
- Dans un `sh '...'` entre **guillemets simples**, `$DOCKER_PASS` est lu par le shell ; entre guillemets doubles, Groovy l'insérerait lui-même dans la commande (et Jenkins avertit d'une fuite possible).
- `deploy/cicd/jenkins/init.groovy.d/ecom-setup.groovy` est exécuté à chaque démarrage de Jenkins : il crée le job, déclare SonarQube et Mailpit, et transforme en credentials les fichiers déposés dans `/var/jenkins_home/.secrets/`. C'est pour ça qu'il n'y a presque rien à configurer dans l'interface.
- `deploy/cicd/jenkins/Dockerfile` : l'image Jenkins officielle + le client Docker + le client ArgoCD + les plugins de `plugins.txt` (Git, Pipeline, JUnit, SonarQube, Email Extension…).

#### SonarQube, Newman, Mailpit
- **SonarQube** (http://localhost:9000) lit le code et le rapport de couverture JaCoCo, puis applique une **quality gate** (seuils : bugs, vulnérabilités, couverture du nouveau code…). Quand l'analyse est finie, il prévient Jenkins par un **webhook** (`http://jenkins:8080/sonarqube-webhook/`), et `waitForQualityGate` fait échouer le build si la gate est rouge. Un projet par module : `ecom-product`, `ecom-order`…
- **Newman** exécute en ligne de commande une collection **Postman**. `acceptance/ecom.postman_collection.json` s'ouvre aussi dans Postman (*Import*) : chaque requête a un onglet *Tests* avec ses assertions (`pm.test(...)`), et les valeurs entre `{{…}}` sont des variables (`gateway`, `keycloak`, `token`, `productId`…) remplies par `--env-var` ou par les requêtes précédentes (`pm.collectionVariables.set`).
- **Mailpit** (http://localhost:8025) est un faux serveur de mail : il accepte tout ce qu'on lui envoie et l'affiche dans une boîte web, sans rien envoyer sur Internet. Pour de vrais mails, il suffit de remplacer `mailpit:1025` par un SMTP réel dans `ecom-setup.groovy`.

#### Les fichiers un par un
Seul ce qui diffère du `docker-compose.yaml` racine est détaillé.

**`deploy/cicd/` : les outils CI (Docker Compose)**

| Fichier | Rôle |
|---|---|
| `docker-compose.yaml` | 3 conteneurs sur le réseau `cicd` : **Jenkins** (localhost:8090), **SonarQube** (localhost:9000, base H2 intégrée, 3 volumes), **Mailpit** (boîte web localhost:8025, SMTP 1025). Jenkins tourne en `root` avec le socket Docker de la machine (pour lancer Testcontainers et Newman), `TESTCONTAINERS_HOST_OVERRIDE=host.docker.internal`, volume `maven_repo` pour garder les dépendances Maven. |
| `jenkins/Dockerfile` | image Jenkins officielle (Java 21) + client `docker` + client `argocd` + plugins |
| `jenkins/plugins.txt` | Pipeline, Git, Credentials Binding, JUnit, SonarQube, Email Extension, Stage View |
| `jenkins/init.groovy.d/ecom-setup.groovy` | exécuté à chaque démarrage : saute l'assistant, déclare SonarQube (`http://sonarqube:9000`) et le SMTP (`mailpit:1025`), crée le job `ecom-microservices` (qui lit le `Jenkinsfile` sur GitHub), transforme chaque fichier `/var/jenkins_home/.secrets/<id>` en credential `<id>` puis le supprime. Copié sous le nom `.override`, sinon Jenkins garderait l'ancienne version. |
| `Jenkinsfile` (racine) | les 8 stages du pipeline, relus sur GitHub à chaque build |

**`deploy/k8s/infra/` : l'infrastructure de prod (namespace `ecom`)**

Chaque Service porte **le même nom que dans le compose** (`kafka`, `redis`, `keycloak`…) : les `*-docker.yml` du config-server marchent sans modification.

| Fichier | Contenu | À retenir |
|---|---|---|
| `namespace.yaml` | namespace `ecom` | — |
| `kafka.yaml` | StatefulSet Kafka (KRaft, 1 nœud) + disque 2 Go ; Service `kafka:29092` (pods), `kafka-external` localhost:9092 | StatefulSet car Kafka garde des données |
| `kafka-ui.yaml` | localhost:8087 | — |
| `redis.yaml` | localhost:6379, sans disque | limiteur de débit de la gateway |
| `rabbitmq.yaml` | RabbitMQ + console, 5672 / 15672 | `emptyDir` sur `/var/lib/rabbitmq`, sinon il plante (`eacces`) |
| `keycloak.yaml` | StatefulSet (`start-dev --import-realm`) + disque ; `keycloak:8080` (interne), `keycloak-external` localhost:8088 | admin lu dans le Secret `ecom-env`, realm monté depuis un ConfigMap |
| `zipkin.yaml` | localhost:9411 | — |
| `loki-config.yaml` | Loki en un seul processus (`-target=all`) | plus simple que `read`/`write`/`backend` du compose |
| `loki.yaml` | StatefulSet + disque ; Service `loki-gateway` localhost:3100 | même nom que dans le compose |
| `prometheus.yaml` | localhost:9090 | réutilise `loki/prometheus.yml` |
| `grafana.yaml` | StatefulSet, admin anonyme, localhost:3000 | datasources de `loki/datasources/` |
| `config.alloy` | découvre les pods du namespace, lit leurs journaux par l'API Kubernetes, envoie à Loki (tenant `tenant1`) | remplace la lecture par le socket Docker |
| `alloy.yaml` | ServiceAccount + Role + RoleBinding + Deployment | le Role n'autorise que la lecture des pods et de leurs journaux |
| `kustomization.yaml` | `namespace: ecom`, `resources` (les fichiers ci-dessus), `configMapGenerator` | les ConfigMaps sont fabriqués depuis des fichiers déjà dans le dépôt, sans copie : `keycloak/ecom-app-realm.json`, `loki/prometheus.yml`, `loki/datasources/datasources.yml`, `loki-config.yaml`, `config.alloy` |

**`deploy/k8s/apps/` : les 7 services (namespace `ecom`)**

Chaque fichier (`config-server.yaml`, `eureka.yaml`, `gateway.yaml`, `product.yaml`, `user.yaml`, `order.yaml`, `notification.yaml`) contient :
- **un Deployment** :
  - image `soffiane/<module>` (tag ajouté par `kustomization.yaml`), `SPRING_PROFILES_ACTIVE=docker` ;
  - config-server monte le ConfigMap `config-server-config` sur `/config` (équivalent du dossier monté dans le compose) ;
  - variables lues dans le **Secret `ecom-env`**, mêmes correspondances que le compose (ex. `POSTGRES_URL` ← clé `POSTGRES_PRODUCT_URL`) ;
  - `SPRING_CONFIG_IMPORT=configserver:http://config-server:8888` (gateway, product, user, order) : sans config-server, le pod s'arrête au lieu de tourner sans config ;
  - `EUREKA_INSTANCE_PREFER_IP_ADDRESS=true` : enregistrement Eureka par IP (un nom de pod n'est pas résolvable) ;
  - initContainer `wait-config-server` (équivalent de `depends_on: service_healthy`), sauf config-server et eureka ;
  - sondes `startupProbe` (jusqu'à 3 min au démarrage), `readinessProbe` (pas de trafic tant que pas prêt), `livenessProbe` (redémarrage s'il ne répond plus) ;
  - `limits.memory: 768Mi` (comme `mem_limit`), `enableServiceLinks: false` (pas de `RABBITMQ_PORT=tcp://…` injecté par Kubernetes) ;
- **un Service** : `ClusterIP` (product, user, order, notification, config-server : internes) ou `LoadBalancer` (gateway 8080, eureka 8761 : publiés sur localhost).

`kustomization.yaml` : les 7 fichiers ; `configMapGenerator config-server-config` avec les 8 `config-server/src/main/resources/config/*.yml` lus en place (**un nouveau fichier de config doit être ajouté à cette liste**) ; `images:` + `newTag`, **la seule partie que Jenkins modifie** : changer ce tag et le commiter, c'est déployer.

**`deploy/k8s/test/` : l'environnement de test (namespace `ecom-test`)**

Rien n'est recopié : le test réutilise `infra/` et `apps/` et ne décrit que les différences.

| Fichier | Rôle |
|---|---|
| `namespace.yaml` | namespace `ecom-test` |
| `postgres.yaml`, `mongo.yaml` | PostgreSQL 16 et MongoDB 7 jetables (`emptyDir`) : les tests ne touchent jamais les bases cloud |
| `keycloak-setup.yaml` | Job lancé par ArgoCD après chaque synchronisation (`hook: PostSync`) ; avec `kcadm.sh`, crée le client `ecom-tests` (jeton sans navigateur), le compte `acceptance` de Newman (PRODUCT, USER, ORDER) et le compte admin de user-service. Relançable sans rien casser |
| `create-secret.sh` | crée une seule fois le Secret `ecom-test/ecom-env` (mots de passe aléatoires, URLs des bases jetables, mot de passe `acceptance` déposé dans Jenkins), sans rien afficher |
| `kustomization.yaml` | voir ci-dessous |

Le `kustomization.yaml` de test :
- `namespace: ecom-test` ;
- `resources` : 5 fichiers de `../infra/` (kafka, redis, rabbitmq, keycloak, zipkin : pas d'observabilité complète, pour la mémoire), les 7 de `../apps/`, les fichiers de test ;
- `configMapGenerator` : realm Keycloak + 8 fichiers de config (**liste dupliquée**, à compléter ici aussi) ;
- `patches` (modifient les objets sans toucher aux originaux) : tous les Services en `ClusterIP` ; gateway publiée sur localhost:**18080** et Keycloak sur **18088** ; Keycloak avec `KC_HOSTNAME=http://localhost:8088` (même émetteur de jeton que celui attendu par la gateway) ; utilisateur RabbitMQ lu dans le Secret (`guest` refusé hors localhost) ;
- `images:` : le tag, changé par Jenkins **avant** celui de la prod.

Modifier `apps/product.yaml` change donc **la prod et le test en même temps**.

**`deploy/k8s/argocd/` : ce qu'ArgoCD surveille**

| Fichier | Rôle |
|---|---|
| `infra.yaml` | Application `ecom-infra` : `deploy/k8s/infra` (master) → namespace `ecom` |
| `apps.yaml` | Application `ecom-apps` : `deploy/k8s/apps` → `ecom` |
| `test.yaml` | Application `ecom-test` : `deploy/k8s/test` → `ecom-test` |
| `argocd-cm-patch.yaml` | `--load-restrictor LoadRestrictionsNone` (Kustomize peut lire hors de `deploy/k8s`, ex. les `*.yml` du config-server) + compte `jenkins` (jeton d'API seulement) |
| `argocd-rbac-cm-patch.yaml` | le compte `jenkins` peut lire et synchroniser les Applications et lire le projet `default`, rien d'autre |
| `argocd-server-lb.yaml` | interface et API sur https://localhost:9443 |

Les 3 Applications ont `automated` (déploie dès que Git change), `prune` (supprime ce qui est retiré de Git) et `selfHeal` (annule les modifications faites à la main) : **toute modification passe par un commit**. Les Secrets `ecom-env` ne sont pas dans Git et ArgoCD ne les touche jamais.

**Comment ça s'enchaîne à chaque push**
1. Jenkins compile, teste, analyse (SonarQube) et pousse les images `soffiane/<module>:<sha>`.
2. Sur la branche `deploy`, il fusionne le commit construit, change le `newTag` de `test/kustomization.yaml`, commite, pousse ; ArgoCD déploie `ecom-test`.
3. Newman teste la gateway de test.
4. Si tout passe, Jenkins change le `newTag` de `apps/kustomization.yaml` sur `deploy` ; ArgoCD déploie `ecom`.
5. Mail de résultat dans Mailpit.

#### Commandes kubectl utiles
Toutes en lecture seule, sauf la dernière section. Astuce : `kubectl config set-context --current --namespace=ecom` évite de retaper `-n ecom`. Sous PowerShell, remplacer `grep` par `Select-String`.

**Cluster et nœuds**
```bash
kubectl config current-context        # cluster utilisé en ce moment (docker-desktop)
kubectl config get-contexts           # tous les clusters connus ; changer : kubectl config use-context <nom>
kubectl cluster-info                  # adresse de l'API Kubernetes
kubectl get nodes -o wide             # les machines du cluster (ici une seule : desktop-control-plane), IP, version
kubectl describe node desktop-control-plane   # capacité CPU/mémoire, ce qui est réservé, pods présents
kubectl top nodes                     # consommation réelle (uniquement si metrics-server est installé, pas par défaut)
kubectl version                       # version du client et du serveur
```

**Namespaces : vue d'ensemble**
```bash
kubectl get namespaces                # ecom (prod), ecom-test, argocd, kube-system…
kubectl get all -n ecom               # pods + deployments + statefulsets + services + replicasets d'un coup
kubectl get pods -A                   # tous les pods de tous les namespaces
kubectl api-resources                 # tous les types d'objets et leur nom court (po, svc, deploy, sts, cm…)
```

**Pods : ce qui tourne vraiment**
```bash
kubectl get pods -n ecom                      # READY 1/1 = prêt ; STATUS ; RESTARTS = nombre de redémarrages
kubectl get pods -n ecom -o wide              # + IP du pod et nœud
kubectl get pods -n ecom -w                   # suit les changements en direct (Ctrl+C pour sortir)
kubectl get pods -n ecom -l app=product       # filtre par étiquette
kubectl describe pod -n ecom <pod>            # image, variables, sondes, volumes et surtout les Events en bas
kubectl get events -n ecom --sort-by=.lastTimestamp   # ce qui s'est passé récemment (pull d'image, sonde en échec, OOM…)
```

| Statut | Signification |
|---|---|
| `Running` + `1/1` | tout va bien |
| `Running` + `0/1` | le conteneur tourne mais la `readinessProbe` échoue (pas encore prêt, ou config manquante) |
| `Init:0/1` | l'initContainer attend encore (ici : config-server pas prêt) |
| `CrashLoopBackOff` | l'application s'arrête et Kubernetes la relance en boucle → lire les journaux avec `--previous` |
| `ImagePullBackOff` / `ErrImagePull` | image introuvable ou accès refusé (tag, nom, identifiants Docker Hub) |
| `Pending` | pas de place sur le nœud, ou disque (PVC) non disponible → `describe pod` |
| `OOMKilled` (dans `describe`) | a dépassé `limits.memory` (768Mi) |
| `Completed` | un Job qui a fini (normal pour `keycloak-setup`) |

**Journaux**
```bash
kubectl logs -n ecom deploy/product                 # journaux d'un service (pod choisi par Kubernetes)
kubectl logs -n ecom deploy/product -f              # en continu
kubectl logs -n ecom deploy/product --since=10m     # les 10 dernières minutes
kubectl logs -n ecom deploy/product --previous      # ceux du conteneur précédent, celui qui a planté
kubectl logs -n ecom deploy/gateway -c wait-config-server   # journaux de l'initContainer
kubectl logs -n ecom deploy/gateway | grep ERROR    # filtrer
```

**Deployments, StatefulSets : les versions déployées**
```bash
kubectl get deploy -n ecom                    # READY 1/1, UP-TO-DATE, AVAILABLE
kubectl get sts -n ecom                       # Kafka, Keycloak, Loki, Grafana
kubectl get deploy -n ecom -o custom-columns=NOM:.metadata.name,IMAGE:.spec.template.spec.containers[0].image
                                              # tag d'image de chaque service (ex. soffiane/product:46acfd1)
kubectl rollout status -n ecom deploy/product # attend la fin d'un déploiement en cours
kubectl rollout history -n ecom deploy/product   # les versions successives
kubectl get deploy -n ecom product -o yaml    # le manifest tel que le cluster le voit (avec ce que Kustomize a ajouté)
```

**Services et accès réseau**
```bash
kubectl get svc -n ecom                       # TYPE (ClusterIP / LoadBalancer), PORT(S), EXTERNAL-IP (localhost pour les LB)
kubectl get endpoints -n ecom product         # les IP des pods derrière un Service ; vide = aucun pod prêt
kubectl port-forward -n ecom svc/product 18081:8081   # rend un Service interne joignable sur localhost:18081 (Ctrl+C pour arrêter)
kubectl run -n ecom tmp --rm -it --image=busybox --restart=Never -- wget -qO- http://product:8081/actuator/health
                                              # test depuis l'intérieur du cluster (pod jetable, supprimé à la sortie)
```

**Configuration, secrets, disques**
```bash
kubectl get configmap -n ecom                 # config-server-config-<suffixe>, keycloak-realm-…, prometheus-config-…
kubectl describe configmap -n ecom <nom>      # contenu (les fichiers *.yml du config-server)
kubectl get secret -n ecom                    # ecom-env
kubectl describe secret -n ecom ecom-env      # la liste des clés avec leur taille, SANS les valeurs
kubectl get pvc -n ecom                       # disques : Bound = attaché ; data-keycloak-0, data-kafka-0…
kubectl exec -n ecom deploy/product -- env | grep -i postgres   # variables vues par le conteneur (⚠ affiche les valeurs)
```

**Entrer dans un conteneur**
```bash
kubectl exec -n ecom -it deploy/product -- sh           # shell dans le conteneur (exit pour sortir)
kubectl exec -n ecom deploy/product -- wget -qO- localhost:8081/actuator/health/readiness
```

**ArgoCD depuis kubectl**
```bash
kubectl get applications -n argocd            # SYNC STATUS (Synced/OutOfSync) et HEALTH (Healthy/Progressing/Degraded)
kubectl get application -n argocd ecom-apps -o jsonpath='{.status.sync.revision}'   # commit Git déployé
kubectl describe application -n argocd ecom-apps   # détail d'une erreur de synchronisation
```

**Vérifications rapides pour ce projet**
```bash
kubectl get pods -n ecom; kubectl get pods -n ecom-test               # tout en 1/1 Running ?
curl -s -o /dev/null -w '%{http_code}\n' localhost:8080/actuator/health/readiness   # gateway de prod : 200
curl -s -o /dev/null -w '%{http_code}\n' localhost:8080/products                    # sans jeton : 401
curl -s -o /dev/null -w '%{http_code}\n' localhost:18080/actuator/health/readiness  # gateway de test : 200
kubectl get applications -n argocd                                    # 3 × Synced / Healthy
```

**Actions (elles modifient le cluster)**
```bash
kubectl rollout restart -n ecom deploy/product    # redémarre les pods d'un service (ArgoCD ne l'annule pas)
kubectl delete pod -n ecom <pod>                  # supprime un pod : le Deployment en recrée un aussitôt
kubectl scale -n ecom deploy/product --replicas=2 # ⚠ annulé par ArgoCD (selfHeal) : passer par Git
kubectl edit -n ecom deploy/product               # ⚠ idem, annulé par ArgoCD en quelques secondes
```

**Diagnostiquer un service qui ne marche pas** : `get pods` (statut) → `describe pod` (Events en bas) → `logs` / `logs --previous` (erreur de l'application) → `get endpoints` (le Service a-t-il un pod derrière ?).

### Étape 0 : activer Kubernetes
Docker Desktop → Settings → Kubernetes → *Enable Kubernetes*. Vérifier : `kubectl config current-context` → `docker-desktop`. Prévoir au moins 12 Go de mémoire pour Docker (cluster complet + outils CI).

### Étape 1 : lancer et configurer les outils CI
```bash
docker compose -f deploy/cicd/docker-compose.yaml up -d --build
```
**Configuré automatiquement** par `deploy/cicd/jenkins/init.groovy.d/ecom-setup.groovy` (copié dans l'image, rejoué à chaque démarrage de Jenkins) : assistant d'installation sauté, URL `http://localhost:8090/`, serveur SonarQube **`sonarqube`** (`http://sonarqube:9000`, credential `sonar-token`), SMTP `mailpit:1025` (mailer de base et Extended E-mail), job Pipeline **`ecom-microservices`** (dépôt public, branche `*/master`, `Jenkinsfile`).

**Une seule fois, côté SonarQube** (API avec le compte `admin`/`admin` d'origine) :
```bash
SUB=$(docker network inspect cicd_cicd --format '{{(index .IPAM.Config 0).Subnet}}')
# un webhook vers une adresse privée est refusé sans cette autorisation
curl -u admin:admin -X POST localhost:9000/api/settings/set --data-urlencode key=sonar.validateWebhooks.allowedAddresses --data-urlencode "values=$SUB"
curl -u admin:admin -X POST localhost:9000/api/webhooks/create --data-urlencode name=jenkins --data-urlencode url=http://jenkins:8080/sonarqube-webhook/
# jeton d'analyse transmis directement à Jenkins (jamais affiché), converti en credential sonar-token au redémarrage
curl -s -u admin:admin -X POST localhost:9000/api/user_tokens/generate --data-urlencode name=jenkins --data-urlencode type=GLOBAL_ANALYSIS_TOKEN \
  | python -c "import sys,json; sys.stdout.write(json.load(sys.stdin)['token'])" \
  | docker exec -i jenkins sh -c 'cat > /var/jenkins_home/.sonar-token'
docker restart jenkins
```
Sans le webhook, `waitForQualityGate` attend jusqu'au timeout (10 min). Changer ensuite le mot de passe `admin` de SonarQube à la première connexion sur http://localhost:9000.

**À faire à la main** (jetons personnels) :
1. Connexion à http://localhost:8090 : utilisateur `admin`, mot de passe `docker exec jenkins cat /var/jenkins_home/secrets/initialAdminPassword` (le changer ensuite : admin → Security).
2. Manage Jenkins → Credentials → System → Global credentials → *Add Credentials*, type *Username with password* :

   | ID | Username | Password |
   |---|---|---|
   | `dockerhub` | identifiant Docker Hub | Personal Access Token Docker Hub (Read & Write) |
   | `github` | identifiant GitHub | PAT *fine-grained* limité à ce dépôt, permission **Contents: Read and write** |

3. Job `ecom-microservices` → *Build Now*. Le déclencheur `pollSCM` du Jenkinsfile n'est enregistré qu'après ce premier build.

### Étape 2 : ce que fait le pipeline
| Stage | Commande | Échec si |
|---|---|---|
| 1. Checkout | `checkout scm` (plugin Git), `SHORT_SHA` ; un commit `[skip ci]` saute tous les stages et le mail | — |
| 2. Build | `sh ./mvnw -B compile` dans chaque module (le wrapper fixe la version de Maven : pas de plugin Maven Integration) | erreur de compilation |
| 3. Tests | `sh ./mvnw -B verify` : tests unitaires (JUnit 5, Mockito) et d'intégration (Testcontainers), couverture JaCoCo ; rapports publiés par le plugin JUnit | un test échoue |
| 4. SonarQube | `sonar-maven-plugin:sonar`, projet `ecom-<module>`, puis `waitForQualityGate abortPipeline: true` | quality gate rouge |
| 5. Image | `jib:build -Djib.to.tags=$SHORT_SHA` : `soffiane/<module>:latest` et `:<sha>` sur Docker Hub. C'est le livrable : Jib part des classes, pas du jar | push refusé (PAT) |
| 6. Déploiement de test | sur la branche `deploy` : fusion du commit construit (`ci: merge master <sha>`), `newTag: "<sha>"` dans `deploy/k8s/test/kustomization.yaml`, commit `ci: deploy test <sha>`, push ; `argocd app wait ecom-test --sync --health` | pods pas prêts en 15 min |
| 7. Tests d'acceptation | attente que la gateway de test route vers product, user et order (au plus 3 min chacun), puis Newman (`postman/newman`, lancé par le socket Docker) sur `host.docker.internal:18080`, rapport JUnit publié | une assertion échoue : **la production n'est pas touchée** |
| 8. Déploiement en production | même chose sur `deploy/k8s/apps/kustomization.yaml` (branche `deploy`), `argocd app wait ecom-apps` | pods pas prêts en 15 min |
| post | `emailext` vers `dev@ecom.local` : résultat, commit, lien ; journal joint en cas d'échec | — |

Pourquoi pas le plugin Maven Integration, Helm ni Kubernetes Continuous Deploy : le premier sert aux jobs « Maven project » (déconseillés au profit de Pipeline), le dépôt utilise déjà Kustomize (compris nativement par ArgoCD), et le plugin Kubernetes CD est abandonné ; surtout, **ArgoCD déploie les deux environnements**, Jenkins ne fait que promouvoir le tag par des commits. Selenium / Cypress testent une interface web : il n'y en a pas encore, d'où Newman pour l'API.

### Pipeline validé
Premier build entièrement vert : **n°10** (commit `46acfd1`), environ 7 minutes.

| Stage | Durée |
|---|---|
| 1. Checkout | 1 s |
| 2. Build | 16 s |
| 3. Tests | 3 min 05 |
| 4. SonarQube | 1 min 03 |
| 5. Image | 52 s |
| 6. Déploiement de test | 29 s |
| 7. Tests d'acceptation | 37 s (dont l'attente du routage) |
| 8. Déploiement en production | 30 s |

Résultat : 7 images `soffiane/<module>:46acfd1` sur Docker Hub, commits `ci: deploy test 46acfd1` puis `ci: deploy prod 46acfd1` sur master, `ecom` et `ecom-test` sur ce tag, les trois Applications ArgoCD *Synced* / *Healthy*, mail **SUCCESS** dans Mailpit. Avant lui, les builds n°6 et n°8 ont été arrêtés au stage 7 : les tests d'acceptation ont empêché deux versions défectueuses d'atteindre la production.

### Dépannage du pipeline (problèmes rencontrés)
| Symptôme | Cause | Correction |
|---|---|---|
| stage 5 : `incorrect username or password` sur `auth.docker.io` | credential `dockerhub` avec le mot de passe du compte ou l'e-mail | identifiant Docker Hub + *Personal Access Token* Read & Write |
| stage 6 : `URL rejected: Bad hostname` au `git push` | la valeur du credential `github` contenait un `@` (mot de passe du compte), écrite dans l'URL | jeton *fine-grained* ; le `Jenkinsfile` donne maintenant le jeton à git par la liaison `gitUsernamePassword` (`GIT_ASKPASS`), jamais dans l'URL |
| stage 6 : `permission denied: projects, get` | le compte ArgoCD `jenkins` ne pouvait pas lire le projet `default` | ligne `projects, get` dans `argocd-rbac-cm-patch.yaml` |
| stage 7 : 500 sur toutes les routes, pods pourtant prêts | la gateway a démarré pendant le remplacement de config-server et a tourné sans sa configuration (import `optional:`) | `SPRING_CONFIG_IMPORT` obligatoire dans les manifests : le pod redémarre au lieu de tourner mal configuré |
| stage 7 : 503 juste après le déploiement | la gateway ne voit les nouvelles instances qu'après leur enregistrement Eureka (cache ~30 s) | attente du routage avant Newman |
| mail d'échec jamais reçu | journal de 54 Mo joint au mail, au-delà des 50 Mo acceptés par Mailpit | journal zippé (`compressLog: true`) |
| échec sans raison apparente | lire le journal : build → *Console Output*, ou `kubectl describe pod` / `kubectl logs` dans le namespace concerné | — |


**Branche `deploy`** : Jenkins ne surveille que master et écrit ses commits de déploiement sur `deploy`, la branche suivie par les trois Applications ArgoCD. Un `git push` sur master donne donc un build et un seul (pas de build parasite pour les commits du pipeline). Conséquences :
- sur master, les `newTag` ne changent plus : la version déployée se lit sur `deploy` (`git show origin/deploy:deploy/k8s/apps/kustomization.yaml`), dans ArgoCD ou avec `kubectl get deploy -n ecom -o custom-columns=…` ;
- un changement de manifest fait sur master n'est appliqué qu'au build suivant, quand le stage 6 fusionne master dans `deploy` — et il part alors **en même temps** en test et en prod (les deux environnements lisent les mêmes fichiers) : seuls les tags d'image attendent Newman ;
- ne jamais modifier `deploy` à la main : la fusion du build suivant pourrait entrer en conflit (stage 6 en échec) ;
- `[skip ci]` dans un commit de master (documentation) saute tous les stages et le mail.

### Étape 3 : premier déploiement Kubernetes (sans ArgoCD, pour valider)
```bash
docker compose down                                             # libère les ports du compose racine
kubectl create namespace ecom
kubectl -n ecom create secret generic ecom-env --from-env-file=.env   # secrets depuis le .env racine, jamais dans Git
kubectl kustomize --load-restrictor LoadRestrictionsNone deploy/k8s/infra | kubectl apply -f -
kubectl kustomize --load-restrictor LoadRestrictionsNone deploy/k8s/apps  | kubectl apply -f -
kubectl -n ecom get pods -w
```
Après une modification du `.env` : `kubectl -n ecom create secret generic ecom-env --from-env-file=.env --dry-run=client -o yaml | kubectl apply -f -`, puis `kubectl -n ecom rollout restart deploy`.
Le `.env` doit contenir `KC_BOOTSTRAP_ADMIN_USERNAME` et `KC_BOOTSTRAP_ADMIN_PASSWORD` : contrairement au compose (`:-admin`), un `secretKeyRef` n'a pas de valeur par défaut, et sans ces clés Keycloak démarre **sans aucun compte admin**. Ils ne servent qu'au premier démarrage (volume vide) : s'ils manquaient, les ajouter, recréer le Secret, puis `kubectl -n ecom scale statefulset keycloak --replicas=0`, `kubectl -n ecom delete pvc data-keycloak-0`, `--replicas=1`.
Keycloak repart d'un volume vide : le realm est importé, mais **pas les utilisateurs** (recréer le compte d'administration utilisé par user-service et les comptes de test).
Le Kubernetes de Docker Desktop utilise les images du Docker local : les images construites par `jib:dockerBuild` sont visibles sans push.

### Étape 3 bis : environnement de test `ecom-test`
```bash
bash deploy/k8s/test/create-secret.sh      # Secret ecom-test/ecom-env (mots de passe aléatoires, rien d'affiché) + mot de passe du compte acceptance déposé dans Jenkins
docker restart jenkins                      # crée le credential acceptance-password
kubectl kustomize --load-restrictor LoadRestrictionsNone deploy/k8s/test | kubectl apply -f -
```
- Mêmes fichiers que `ecom` (`../infra/*.yaml`, `../apps/*.yaml`) sans l'observabilité, avec **PostgreSQL et MongoDB jetables** (emptyDir) : les tests n'écrivent jamais dans les bases cloud. Kafka, Redis, RabbitMQ et Keycloak sont propres au namespace (un Kafka partagé ferait consommer les commandes de test par le notification de prod).
- Tous les Services en `ClusterIP`, sauf la gateway (**localhost:18080**) et Keycloak (**localhost:18088**) : les ports 8080 / 8088 appartiennent à `ecom`.
- Keycloak de test avec `KC_HOSTNAME=http://localhost:8088` : l'`iss` des jetons reste celui attendu par `gateway-docker.yml`, même demandé sur 18088.
- Job `keycloak-setup` (hook ArgoCD PostSync, idempotent, `kcadm.sh`) : client `ecom-tests` (password grant, **uniquement en test**), utilisateur `acceptance` (rôles `PRODUCT`, `USER`, `ORDER`) et compte admin de user-service.
- Environ 7 Go de mémoire en plus ; lancer Newman à la main : voir « Comment vérifier ».

### Étape 4 : ArgoCD
```bash
kubectl create namespace argocd
kubectl apply -n argocd --server-side -f https://raw.githubusercontent.com/argoproj/argo-cd/stable/manifests/install.yaml   # --server-side : les CRD dépassent la limite du mode client
kubectl -n argocd patch configmap argocd-cm --type merge --patch-file deploy/k8s/argocd/argocd-cm-patch.yaml
kubectl -n argocd rollout restart deploy argocd-repo-server
kubectl -n argocd patch configmap argocd-rbac-cm --type merge --patch-file deploy/k8s/argocd/argocd-rbac-cm-patch.yaml
kubectl apply -f deploy/k8s/argocd/argocd-server-lb.yaml                                              # UI et API : https://localhost:9443
kubectl apply -n argocd -f deploy/k8s/argocd/infra.yaml -f deploy/k8s/argocd/apps.yaml -f deploy/k8s/argocd/test.yaml
kubectl -n argocd get secret argocd-initial-admin-secret -o jsonpath="{.data.password}" | base64 -d   # mot de passe de « admin »
```
Jeton d'API du compte `jenkins` (droits `get` et `sync` sur les Applications uniquement), transmis à Jenkins sans être affiché :
```bash
AP=$(kubectl -n argocd get secret argocd-initial-admin-secret -o jsonpath='{.data.password}' | base64 -d)
S=$(curl -sk -H 'Content-Type: application/json' https://localhost:9443/api/v1/session -d "{\"username\":\"admin\",\"password\":\"$AP\"}" | python -c "import sys,json; print(json.load(sys.stdin)['token'])")
curl -sk -X POST -H 'Content-Type: application/json' -H "Authorization: Bearer $S" https://localhost:9443/api/v1/account/jenkins/token -d '{"name":"jenkins"}' \
  | python -c "import sys,json; sys.stdout.write(json.load(sys.stdin)['token'])" \
  | docker exec -i jenkins sh -c 'mkdir -p /var/jenkins_home/.secrets && cat > /var/jenkins_home/.secrets/argocd-token'
docker restart jenkins                                                                                 # crée le credential argocd-token
```
Si le dépôt GitHub est privé : Settings → Repositories → *Connect repo* (HTTPS, PAT en lecture seule). ArgoCD interroge le dépôt toutes les 3 minutes : après le commit de Jenkins, le nouveau tag est déployé sans intervention (*Refresh* pour ne pas attendre).

### Comment vérifier
| Quoi | Comment | Attendu |
|---|---|---|
| Outils CI | http://localhost:8090, http://localhost:9000, http://localhost:8025 | les trois pages répondent |
| Pipeline vert | *Build Now* sur le job | 8 stages verts, 7 projets `ecom-*` dans SonarQube avec couverture, 7 tags `<sha>` sur Docker Hub, commits `ci: deploy test …` puis `ci: deploy prod … [skip ci]` sur GitHub, rapport Newman dans *Test Result*, mail **SUCCESS** dans Mailpit |
| Pipeline rouge | pousser un commit qui casse un test | mail **FAILURE** avec le journal joint, aucune image poussée, aucun commit de déploiement |
| Acceptation bloquante | casser une assertion de `acceptance/ecom.postman_collection.json` | stage 7 rouge, `ecom-test` a le nouveau tag, `ecom` garde l'ancien |
| Newman à la main | `P=$(kubectl -n ecom-test get secret ecom-env -o jsonpath='{.data.ACCEPTANCE_PASSWORD}' \| base64 -d)` puis `docker run --rm -v "$(pwd -W)/acceptance:/etc/newman" postman/newman:6-alpine run ecom.postman_collection.json --env-var gateway=http://host.docker.internal:18080 --env-var keycloak=http://host.docker.internal:18088 --env-var "password=$P" --delay-request 1100` (Git Bash : `MSYS_NO_PATHCONV=1`) | 7 requêtes, 9 assertions vertes ; la commande arrive dans les logs du notification de `ecom-test` uniquement |
| Cluster | `kubectl -n ecom get pods` | tous `Running` et `READY 1/1` |
| Gateway | `curl -i localhost:8080/actuator/health/readiness` puis `curl -i localhost:8080/products` | 200, puis 401 sans jeton |
| Déploiement du tag | `kubectl -n ecom get deploy product -o jsonpath='{..image}'` | `soffiane/product:<sha du dernier build>` |
| ArgoCD | UI https://localhost:9443 | `ecom-infra`, `ecom-apps` et `ecom-test` *Synced* / *Healthy* |
| Observabilité | Grafana http://localhost:3000 → Explore → Loki `{namespace="ecom"}` ; Prometheus http://localhost:9090/targets | logs des pods ; cibles `product:8081`… UP (`host.docker.internal` DOWN, normal) |

Limites connues : Poll SCM (jusqu'à 2 min de délai, pas de webhook vers localhost) ; les 7 modules sont reconstruits à chaque push ; Jenkins tourne en root avec le socket Docker (local uniquement) ; SonarQube sur sa base H2 intégrée (non migrable) ; bases de données toujours dans le cloud (Secret `ecom-env`) ; un seul réplica par composant ; pas de scan de vulnérabilités (Trivy / OWASP).

## Tests

```bash
cd <module> && ./mvnw test                     # unitaires + intégration (Docker requis)
./mvnw -Dtest=CartServiceTest test             # une classe
```

- Unitaires (Mockito), tranches web (`@WebMvcTest`), intégration/E2E (`@SpringBootTest` + Testcontainers PostgreSQL / MongoDB, profil `test`, sans config-server).
- Dans `order`, chaque `@SpringBootTest` désactive le client de configuration (`spring.cloud.config.enabled=false`) : sinon un config-server lancé en local est importé et remplace la configuration de test.
- Dans `order`, `ProductClient` et `UserClient` sont mockés : product-service et user-service n'ont pas besoin de tourner. `StreamBridge` est aussi mocké : pas besoin de Kafka (l'envoi de l'événement est vérifié dans `OrderServiceTest`).
- Couverture mesurée avec JaCoCo à **100 % des lignes et des branches** sur order, product et user (plugin non déclaré dans les POM) :
  ```bash
  ./mvnw clean org.jacoco:jacoco-maven-plugin:0.8.12:prepare-agent test org.jacoco:jacoco-maven-plugin:0.8.12:report
  # rapport : target/site/jacoco/index.html
  ```

## Historique du projet
1. **Socle** : monorepo de microservices product / user / order, configuration centralisée avec Spring Cloud Config (+ Bus RabbitMQ).
2. **Revue de code** et corrections.
3. **Documentation d'API** avec springdoc (Swagger UI) et **migrations Flyway** pour order (schéma `order_service`, `ddl-auto: validate`).
4. **Découverte de services Eureka** et communication inter-services : order appelle product et user via `RestClient` load-balancé ; identifiant utilisateur passé en `String` (migration `V2`) ; gestion des 404 distants ; prix unitaires.
5. **Couverture de tests à 100 %** (lignes et branches) sur les trois services.
6. **Observabilité** : Loki + Alloy (stockage passé de MinIO au filesystem), Prometheus + Grafana (datasources provisionnées, uid fixe), correction de la rotation des logs (`%i`).
7. **Traces distribuées** avec Micrometer Tracing + Zipkin, endpoints actuator exclus du tracing.
8. **API gateway** (Spring Cloud Gateway, en cours) et **nettoyage des traces** : gateway échantillonnée à 100 %, spans Spring Security orphelins et appels Eureka exclus ; `/error` en `permitAll` (les 500 n'étaient plus masqués en 403).
9. **Circuit breaker** Resilience4j sur `addToCart` (un `HealthIndicator` compatible Boot 4 et un logger d'événements ont été essayés puis retirés).
10. **Tolérance aux pannes** : retry dans order (erreurs réseau seulement) et dans la gateway, circuit breaker et fallback 503 dans la gateway, rate limiting (Resilience4j sur `/message`, Redis dans la gateway).
11. **Communication asynchrone** : order publie un `OrderCreatedEvent` sur RabbitMQ à chaque commande (`order.exchange` → `order.queue`), consommé par le nouveau service notification ; broker CloudAMQP et bases cloud configurés par des fichiers `.env`.
12. **Kafka, Spring Cloud Function et Spring Cloud Stream** : l'événement de commande passe par Kafka (conteneur KRaft + kafka-ui) ; order publie avec `StreamBridge`, notification consomme avec un `Consumer<OrderCreatedEvent>` ; code RabbitMQ commenté.
13. **Sécurité avec Keycloak** : la gateway valide les JWT et vérifie les rôles client de `oauth2-pkce` par route ; inscription publique ; user-service vérifie aussi le token et crée chaque utilisateur dans Keycloak via l'API d'administration (rôle `USER`, compensation en cas d'échec) ; order transmet le token à user-service.
14. **Dockerisation** : images construites par Dockerfile, puis Cloud Native Buildpacks (health-checker pour les healthchecks), puis Jib (méthode active, images `soffiane/<module>`) ; configuration `*-docker.yml` par nom de service, correction de la clé Zipkin pour Boot 4, ports des services commentés (accès par la gateway).
15. **Bonnes pratiques de production** (audit, voir [TODO](#todo--bonnes-pratiques-microservices-restant-à-mettre-en-place)) : actuator restreint (plus de `shutdown` ni de `"*"`), probes et healthchecks, Flyway pour product, timeouts d'order ; puis un circuit breaker par service dans la gateway, retry limité aux GET, quota par utilisateur, DLQ Kafka, conteneurs non root avec limites mémoire, logs JSON dans Docker, Prometheus sur les conteneurs, échantillonnage des traces paramétrable, versions alignées (Boot 4.2.0, Cloud 2026.0.0).
16. **CI/CD** (voir [CI/CD](#cicd--jenkins-sonarqube-jib-argocd-kubernetes)) : Jenkins, SonarQube (JaCoCo dans les 7 poms) et Mailpit en conteneurs, `Jenkinsfile` (tests, quality gate, images Jib taguées par commit, commit GitOps, mail), manifests Kustomize `deploy/k8s` (infra + 7 services) déployés par ArgoCD sur le Kubernetes de Docker Desktop.

## À venir / points ouverts
- Sécurité : product et order restent en `permitAll` : dans Docker leurs ports ne sont pas publiés (accès uniquement par la gateway), mais hors Docker (`spring-boot:run`) ils restent joignables directement sans token ; les endpoints actuator exposés (`health` avec détails, `info`, `prometheus`) restent publics sur product, user et order ; un compte inscrit reçoit `USER` et peut donc lister et modifier tous les utilisateurs ; pas d'export du realm versionné dans le dépôt.
- Résilience des appels inter-services : timeouts, étendre le circuit breaker aux autres appels distants (lecture du panier, commande), un breaker par service distant dans order et dans la gateway.
- Le contrôle de stock à l'ajout au panier ne tient pas compte de la quantité déjà dans le panier.

## Annexe : réduire le disque virtuel de Docker Desktop (Windows / WSL2)
Docker Desktop stocke images, volumes et cache dans `%LOCALAPPDATA%\Docker\wsl\disk\docker_data.vhdx`. Ce fichier grossit mais ne rétrécit jamais seul : supprimer des images libère de l'espace *dans* le disque virtuel, pas sur le disque Windows. Il faut donc d'abord libérer l'espace dans Docker, puis compacter le fichier.

### Étape 1 : libérer l'espace dans Docker
`docker system df` montre ce qui est récupérable (colonne `RECLAIMABLE`).
```powershell
docker image prune -a          # images non utilisées par un conteneur (même arrêté) ; à retélécharger / reconstruire ensuite
docker builder prune -a        # cache de build
docker volume ls -q | Select-String '^pack-cache' | ForEach-Object { docker volume rm $_.Line }   # caches buildpacks de spring-boot:build-image
```
- `spring-boot:build-image` laisse deux volumes `pack-cache-*` par image (seul effet de leur suppression : le prochain build est plus lent). Un build interrompu peut aussi laisser un conteneur arrêté créé depuis une image `pack.local/builder/...`, avec des volumes `pack-app-*` / `pack-layers-*` : `docker ps -a`, puis `docker rm <conteneur>` avant de supprimer ces volumes.
- **Ne pas utiliser `docker volume prune -a` ni `docker system prune -a --volumes`** : ils suppriment aussi les volumes nommés non utilisés à ce moment (`keycloak_data`, `kafka_data`, `grafana-data`, `loki-data`… dès que leur stack a été arrêtée par `down`), donc les realms Keycloak, les dashboards Grafana et les logs.

### Étape 2 : compacter le fichier `.vhdx`
1. Quitter Docker Desktop (icône → *Quit*), puis arrêter WSL :
   ```powershell
   wsl --shutdown
   ```
2. Dans un PowerShell **administrateur** :
   ```powershell
   diskpart
   ```
   puis, dans diskpart :
   ```
   select vdisk file="C:\Users\<utilisateur>\AppData\Local\Docker\wsl\disk\docker_data.vhdx"
   attach vdisk readonly
   compact vdisk
   detach vdisk
   exit
   ```
   Variante si le module Hyper-V est installé : `Optimize-VHD -Path "$env:LOCALAPPDATA\Docker\wsl\disk\docker_data.vhdx" -Mode Full`.
3. Relancer Docker Desktop.

## TODO : bonnes pratiques microservices restant à mettre en place

Issu d'un audit de l'architecture (décembre 2026), en vue d'un passage en production par un pipeline CI/CD.

### Déjà corrigé

Premier lot (décembre 2026) : endpoint `shutdown` et exposition `"*"` d'actuator, Flyway pour product, timeouts des appels order → product/user, probes et healthchecks des services (voir « Actuator et healthchecks »).

Second lot (janvier 2027), anciens réglages conservés en commentaire :

| Point | Changement | Comment vérifier |
|---|---|---|
| Détails de santé publics | order : `show-details: when-authorized` (actuator y est en `permitAll`) | `curl localhost:8083/actuator/health` (order lancé depuis l'IDE) → `{"status":"UP"}` sans `components` |
| Mot de passe Keycloak en clair | `KC_BOOTSTRAP_ADMIN_USERNAME/PASSWORD` lus dans le `.env` racine (défaut de dev `admin`) | Ajouter les deux variables au `.env` ; elles ne servent qu'au premier démarrage (volume `keycloak_data` vide). Sur le volume existant, changer le mot de passe dans la console (realm master → Users → admin → Credentials) |
| Pas de DLQ côté notification | 3 tentatives puis topic `order.exchange.new.dlq` (`enableDlq`) | kafka-ui (http://localhost:8087) → topic `order.exchange.new` → Produce message : `pas du json`. Les logs de notification montrent 3 échecs, puis le message apparaît dans `order.exchange.new.dlq` |
| Un breaker partagé par toutes les routes | un breaker par service (`productBreaker`, `userBreaker`, `orderBreaker`, `eurekaBreaker`, réglages `configs.default`) | `GatewayConfigTest.productRoute_shouldUseOneTokenPerClientRequestAndFallBackWhenServiceIsDown`. À la main : `docker stop product`, 6 `GET /products` avec token (503), puis `GET /users` avec token → réponse normale, pas le fallback |
| `POST` rejoués par la gateway | retry de la route product limité à GET | `GatewayConfigTest.productRoute_shouldNotRetryPostWhenServiceIsDown` (1 seule tentative) |
| Rate limiting par IP | clé = `user:<sub du JWT>` si authentifié, sinon IP | `GatewayConfigTest.keyResolver_shouldUseAuthenticatedUserBeforeClientIp`. À la main : deux comptes, `GET /products` en rafale depuis la même machine → chacun a son propre quota (429 indépendants) ; clés visibles dans Redis : `docker exec shop-redis redis-cli --scan --pattern 'request_rate_limiter*'` |
| Ressources non bornées | `mem_limit: 768m` sur les 7 services, `-XX:MaxRAMPercentage=75` dans les images | `docker stats --no-stream` (colonne LIMIT = 768MiB) ; `docker exec product sh -c 'cat /proc/1/cmdline \| tr "\0" " "'` contient `MaxRAMPercentage=75` |
| Images exécutées en root | `<container><user>1000</user>` dans les 7 poms Jib | `docker exec product id -u` → `1000` |
| Logs texte dans un fichier du conteneur | logs JSON ECS sur stdout dans Docker (`logging.structured.format.console: ecs`, `logging.file.name: ""`) | `docker logs product \| tail -1` → une ligne JSON avec `@timestamp`, `log.level`, `traceId` ; Grafana → Explore → Loki : les lignes des conteneurs sont en JSON (filtre `\| json`) |
| Prometheus aveugle dans Docker | Prometheus aussi sur `ms_network`, cibles `product:8081`, `user:8082`, `order:8083` | http://localhost:9090/targets : les cibles des conteneurs sont UP, celles de `host.docker.internal` DOWN tant que rien ne tourne depuis l'IDE |
| Échantillonnage des traces à 100 % | `probability: ${TRACING_SAMPLING_PROBABILITY:1.0}` dans les 8 fichiers de config | `TRACING_SAMPLING_PROBABILITY=0.1` dans l'environnement d'un service → environ 1 requête sur 10 dans Zipkin |
| Versions incohérentes | tous les modules en Spring Boot 4.2.0 + Spring Cloud 2026.0.0 (eureka n'est plus sur un SNAPSHOT) | `grep -n "<version>4\.\|spring-cloud.version>" */pom.xml` ; `./mvnw test` dans chaque module |
| En-têtes de sécurité | déjà ajoutés par défaut par Spring Security sur la gateway | `curl -sI localhost:8080/products` → `X-Content-Type-Options: nosniff`, `X-Frame-Options: DENY`, `Cache-Control: no-cache…` |

Troisième lot (janvier 2027) :

| Point | Changement | Comment vérifier |
|---|---|---|
| notification non observable | actuator (`health`, `info`, `prometheus`, probes), serveur web 8086, traces Zipkin, healthcheck compose, cible Prometheus ; observation Kafka (`enable-observation`) dans order et notification | `docker ps` → notification `(healthy)` ; http://localhost:9090/targets → `notification:8086` UP ; après un `POST /orders`, Zipkin → la trace de la commande contient un span `notification` (consommation Kafka) |
| Pas de documentation d'API agrégée | Swagger UI de la gateway avec les specs des trois services (`/docs/<service>/v3/api-docs`, publiques) | http://localhost:8080/swagger-ui.html → liste déroulante product / user / order ; `GatewayConfigTest.apiDocsRoute_shouldForwardToServiceOpenApiSpec`, `SecurityRulesTest.apiDocumentation_shouldBePublic` |
| Realm Keycloak non versionné | `keycloak/ecom-app-realm.json` (sans utilisateurs ni clés), importé par `start-dev --import-realm` si le realm n'existe pas | `docker logs keycloak \| grep -i import` → `Realm 'ecom-app' already exists. Import skipped` ; sur un volume vide : `Realm 'ecom-app' imported` |
| Pas de pipeline | pipeline Jenkins (`Jenkinsfile`, 8 stages : build, tests, SonarQube, images, déploiement de test, Newman, prod, mail), voir le chapitre CI/CD. Le workflow GitHub Actions `.github/workflows/ci.yml`, qui refaisait les tests, a été supprimé (non utilisé) | build vert dans Jenkins (localhost:8090) et mail SUCCESS dans Mailpit |

### Reste à faire

| # | Manque | Pourquoi pas encore | Impact du changement |
|---|---|---|---|
| 1 | **Suite du pipeline** : scans Trivy / OWASP des images et des dépendances, webhook GitHub au lieu du Poll SCM, build des seuls modules modifiés (le pipeline Jenkins + ArgoCD est en place, voir « CI/CD ») | demande un Jenkins joignable depuis GitHub (tunnel ou serveur) | étape de scan dans le `Jenkinsfile` ; les tags immuables (`<sha>`) sont déjà utilisés par Kubernetes |
| 2 | **config-server et Eureka sans authentification** | touche les 7 services (identifiants dans chaque client) | basic auth + identifiants dans les `.env` ; un oubli empêche un service de lire sa config ou de s'enregistrer |
| 3 | **product et order font confiance au réseau** (`permitAll`) | décision acceptée pour l'instant (accès direct hors Docker) | resource server JWT dans product et order (comme user) ; les appels internes gardent le token (déjà propagé par order) ; tests à adapter |
| 4 | **Keycloak en mode production** (`start`, PostgreSQL, HTTPS) | nécessite une base et des certificats | nouveau service ou base cloud, realm déjà versionné (`keycloak/ecom-app-realm.json`) |
| 5 | **Actuator sur un port de gestion séparé** (`management.server.port`) | change les healthchecks, Prometheus et la sécurité de chaque service | healthchecks du compose et cibles Prometheus sur le nouveau port |
| 6 | **Transactional outbox** pour l'événement de commande | nouvelle table + relais (job planifié ou Debezium) | l'événement part après le commit ; plus de requête bloquée 60 s si Kafka est en panne |
| 7 | **Idempotence du consommateur** | notification ne fait que journaliser : rien à dédoublonner tant qu'aucune notification réelle n'est envoyée | à faire avec l'envoi réel (table des `orderId` traités) |
| 8 | **Réservation du stock** (`@Version` + décrément) puis **Saga** | change le flux métier de la commande | appel product au `placeOrder`, compensation si la commande échoue, 409 en cas de conflit |
| 9 | **Circuit breaker sur tous les appels d'order** (`getUserCartItems`, `removeFromCart`, `placeOrder`) | `findUser` / `findActiveProduct` sont des appels internes : annotation ignorée, il faut un bean séparé ou le registre | nouveau composant client ; 503 au lieu de 500 quand user-service est en panne |
| 10 | **Une base par service** (comptes limités à leur schéma) | ressources cloud à créer | nouvelles URL/identifiants dans les `.env` |
| 11 | **Pagination** de `GET /products` et `GET /users` | change le format de réponse (contrat d'API) | les clients reçoivent une `Page` au lieu d'une liste |
| 12 | **Haute disponibilité** (2+ instances d'Eureka et du config-server, Kafka 3 brokers) | infrastructure de production (Kubernetes ou équivalent) | en local : mémoire ; en production : réplication Kafka, Eureka en pair |
| 13 | **Tests de contrat** (order ↔ product/user, order ↔ notification) et **test de bout en bout** Kafka | nouveau outillage (Spring Cloud Contract / Pact, Testcontainers Kafka) | à brancher dans le pipeline (#1) |
| 14 | **CORS** sur la gateway | pas encore de frontend (origine inconnue) | à ajouter avec le frontend, limité à son origine |
| 15 | **Rate limiting sur les autres routes** | le quota actuel (1 req/s) est un exemple de cours, inadapté à `/cart` ou `/orders` | définir des quotas par route |
