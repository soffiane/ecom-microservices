# E-commerce microservices

Backend e-commerce découpé en microservices Spring Boot : catalogue produits, utilisateurs, panier et commandes, avec configuration centralisée, découverte de services, logs, métriques et traces distribuées.

## Architecture

```text
                 ┌──────────────┐      ┌──────────────┐
                 │ config-server│      │    eureka    │
                 │    :8888     │      │    :8761     │
                 └──────┬───────┘      └──────┬───────┘
          config (au démarrage)        enregistrement / découverte
        ┌───────────────┼─────────────────────┼───────────────┐
        ▼               ▼                     ▼               ▼
 ┌─────────────┐ ┌─────────────┐       ┌─────────────┐
 │ product     │ │ user        │◄──────│ order       │
 │ :8081       │ │ :8082       │  HTTP │ :8083       │
 │ PostgreSQL  │ │ MongoDB     │       │ PostgreSQL  │
 └─────────────┘ └─────────────┘       └──────┬──────┘
        ▲                                     │ HTTP (load-balancé via Eureka)
        └─────────────────────────────────────┘
```

| Module | Nom applicatif | Port | Stockage | API |
|---|---|---|---|---|
| `config-server/` | `config-server` | 8888 | fichiers YAML (`config/`) | — |
| `eureka/` | `eureka` | 8761 | — | tableau de bord Eureka |
| `gateway/` | `gateway` | 8080 | — | point d'entrée : `/api/v1/**` routé vers les services (en cours) |
| `product/` | `product-service` | 8081 | PostgreSQL (JPA) | `/api/v1/products` |
| `user/` | `user-service` | 8082 | MongoDB | `/api/v1/users` |
| `order/` | `order-service` | 8083 | PostgreSQL (JPA + Flyway, schéma `order_service`) | `/api/v1/cart`, `/api/v1/orders` |
| `notification/` | `notification` | 8086 | — (consomme `order.queue` sur RabbitMQ) | — |

Chaque module est un **projet Maven indépendant** avec son propre `mvnw` (pas de POM parent).

**Stack** : Java 21, Spring Boot 4.1.2, Spring Cloud 2025.1.4 (Config, Bus/RabbitMQ, Netflix Eureka, LoadBalancer), Spring Security, Spring Data JPA / MongoDB, Flyway, springdoc-openapi, Micrometer (Prometheus + Tracing Brave/Zipkin), Lombok, Jackson 3, JUnit 5, Mockito, Testcontainers.

## Démarrage

### Prérequis
- JDK 21, Docker (obligatoire aussi pour les tests : Testcontainers).
- Une instance MongoDB sur `localhost:27017` pour `user-service` (le service MongoDB du `docker-compose.yaml` est commenté).

### Variables d'environnement

| Service | Variables |
|---|---|
| order | `DB_URL` (défaut : PostgreSQL local, schéma `order_service`), `DB_USERNAME`, `DB_PASSWORD`, RabbitMQ |
| product | `POSTGRES_URL`, `POSTGRES_USERNAME`, `POSTGRES_PASSWORD`, RabbitMQ |
| user | `MONGODB_URI` (défaut : `mongodb://localhost:27017/user`), RabbitMQ |
| config-server, notification | RabbitMQ |

RabbitMQ = `RABBITMQ_HOST`, `RABBITMQ_PORT`, `RABBITMQ_USERNAME`, `RABBITMQ_PASSWORD`, `RABBITMQ_VIRTUAL_HOST` (défauts : broker local, `guest`).

Chaque module a un fichier **`.env`** (gitignoré, jamais commité) avec ses valeurs, par exemple les services cloud (PostgreSQL, MongoDB Atlas, CloudAMQP) pour se passer des conteneurs locaux. Il est chargé par Spring (`spring.config.import: optional:file:.env[.properties],optional:file:<module>/.env[.properties]` dans `application.yaml`) : le service peut être lancé depuis son dossier (`./mvnw spring-boot:run`) **ou depuis la racine du dépôt** (répertoire de travail par défaut dans IntelliJ, logs dans `logs/` lus par Alloy). Il n'est pas chargé en profil `test` : les tests restent sur Testcontainers et ne touchent jamais le cloud. Une variable d'environnement du système ou de la configuration de lancement IntelliJ est prioritaire sur le `.env`. Sur CloudAMQP, le vhost est égal au nom d'utilisateur (pas au nom du serveur).

### Ordre de lancement

```bash
docker compose up -d                 # racine : PostgreSQL 16, pgAdmin, RabbitMQ, Redis
(cd loki && docker compose up -d)    # observabilité : Loki, Alloy, Prometheus, Grafana, Zipkin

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
- Les services ne contiennent que leur nom et `spring.config.import: optional:configserver:http://localhost:8888`. **La vraie configuration est dans `config-server/src/main/resources/config/<nom>-service.yml`.**
- Le config-server tourne en profil `native` sur un chemin absolu : une modification des YAML est servie sans redémarrer le config-server (les services, eux, doivent être redémarrés ou rafraîchis via Spring Cloud Bus).
- `order-service` n'a besoin d'aucune préparation de base : Flyway crée le schéma `order_service` et applique `order/src/main/resources/db/migration` (`V1` tables panier/commandes, `V2` `user_id` en `varchar`).

## API

Swagger UI sur chaque service : `http://localhost:<port>/swagger-ui.html` (spec : `/v3/api-docs`).

### product-service (`/api/v1/products`)
| Méthode | Chemin | Description |
|---|---|---|
| GET | `/` | Produits actifs |
| POST | `/` | Créer un produit (`stock` à 0 par défaut) |
| GET | `/{id}` | Produit actif par id (404 si inexistant ou inactif) |
| PUT | `/{id}` | Remplacer un produit |
| DELETE | `/{id}` | Supprimer (suppression physique) |
| GET | `/search?name=` | Recherche par nom (actifs, en stock) ; 404 si aucun résultat |

### user-service (`/api/v1/users`)
| Méthode | Chemin | Description |
|---|---|---|
| GET | `/` | Liste des utilisateurs |
| POST | `/` | Créer un utilisateur (email unique) |
| GET | `/{id}` | Utilisateur par id |
| PUT | `/{id}` | Remplacer un utilisateur (adresse comprise) |

### order-service (`/api/v1/cart`, `/api/v1/orders`)
L'utilisateur est identifié par l'en-tête **`X-User-ID`** (id MongoDB de user-service).

| Méthode | Chemin | Description |
|---|---|---|
| POST | `/api/v1/cart` | Ajouter un produit au panier (vérifie produit actif, stock, utilisateur) |
| DELETE | `/api/v1/cart/items/{productId}` | Retirer une ligne du panier |
| GET | `/api/v1/cart/items` | Contenu du panier |
| POST | `/api/v1/orders` | Passer commande à partir du panier, puis le vider |

Les prix stockés sont **unitaires** ; les totaux sont calculés `prix × quantité`. Produit ou utilisateur introuvable → 404.

**Événement de commande** : après l'enregistrement, `placeOrder` publie un `OrderCreatedEvent` sur RabbitMQ, consommé par le service notification (voir [Communication asynchrone](#communication-asynchrone-rabbitmq)).

## Communication entre services avant Eureka
![img_1.png](img_1.png)

## Communication entre services avec Eureka
- `order` appelle `product` et `user` via des **interfaces HTTP Spring** (`@HttpExchange`) construites sur un `RestClient` **`@LoadBalanced`** : les URL `http://PRODUCT-SERVICE` / `http://USER-SERVICE` sont résolues par Eureka.
- Un builder `RestClient` `@Primary` non load-balancé est déclaré à part : sans lui le client Eureka utiliserait le builder load-balancé et ne pourrait pas s'enregistrer.
- Un 404 distant (`HttpClientErrorException.NotFound`) est converti en « introuvable » ; les autres erreurs distantes remontent en 500.
- `@LoadBalanced` ne répartit que les appels **sortants** d'order.
- Pas de timeout sur ces clients.
- **Retry + circuit breaker (Resilience4j)** sur `addToCart` : `@CircuitBreaker(name = "productService")` et `@Retry(name = "retryBreaker", fallbackMethod = "addToCartFallback")`, configurés dans `config/order-service.yml`. Le circuit breaker (`productService`) a une fenêtre de 10 appels, s'ouvre à 50 % d'échecs à partir de 5 appels, reste ouvert 10 s puis autorise 3 appels d'essai ; il ignore les erreurs métier (`ignoreExceptions`). Le retry (`retryBreaker`) fait 3 tentatives espacées d'1 s, **uniquement sur les erreurs réseau** (`retryExceptions: ResourceAccessException`). Si user-service ou product-service est injoignable après les 3 tentatives, ou si le circuit est ouvert (`CallNotPermittedException`, ni appel ni retry), le fallback logue l'erreur et renvoie **503** « A remote service is unavailable, please retry later ». Les erreurs métier ne sont ni réessayées, ni converties, ni comptées par le circuit breaker : elles gardent leur statut (404 produit/utilisateur introuvable, 400 stock insuffisant). Détails dans le chapitre Tolérance aux pannes.
  - Le fallback doit **relancer une exception** : s'il se termine normalement, l'ajout est considéré réussi (201) alors que rien n'est enregistré.
  - Un fallback par type d'exception technique, jamais `Exception` : sinon il intercepte aussi les erreurs métier (produit introuvable → 201).
- **État des circuit breakers : non visible.** resilience4j 2.3.0 est écrit pour l'API health de Spring Boot 3, son indicateur ne se charge pas en Boot 4 : `/actuator/health` n'a pas d'entrée `circuitBreakers` (`registerHealthIndicator` et `management.health.circuitbreakers.enabled` sont sans effet). Un `HealthIndicator` maison et un logger d'événements avaient été écrits puis retirés ; resilience4j ne logue rien par lui-même. Seul le fallback logue en ERROR.
- **Seul `addToCart` (`POST /api/v1/cart`) est protégé** : passer une commande, lire ou vider le panier appellent aussi user-service mais ne sont pas comptés.

![img_2.png](img_2.png)

## API Gateway (Spring Cloud Gateway)

### Pourquoi une API gateway ?
Sans gateway, chaque client doit gérer seul plusieurs problèmes :
- **connaître l'URL de chaque microservice** (hôte, port, nombre d'instances), qui change à chaque déploiement : c'est le rôle de la découverte de services (Eureka) ;
- **gérer la sécurité et l'authentification** auprès de chaque service ;
- **maîtriser les URL exposées** : sans gateway, tous les endpoints de tous les services sont publics ;
- **centraliser les appels d'API** vers des services qui ont chacun leur propre URL.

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
| Circuit breaker | ✅ routes product, user, order et `/eureka/main` : `gatewayBreaker`, fallback 503 (`FallbackController`) |
| Traces distribuées | ✅ via Zipkin, échantillonnage à 100 % |
| Authentification / autorisation | ⏳ `JwtAuthFilter` écrit mais désactivé, validation du JWT à faire |
| Rate limiting | ✅ route product : `RequestRateLimiter` + `RedisRateLimiter` (1 requête/s), Redis requis (voir Tolérance aux pannes) |
| Agrégation de données de plusieurs services | ❌ |

Les **filtres** interceptent les requêtes entrantes et les réponses :
- un `GlobalFilter` s'applique à toutes les routes (exemple : `LoggingFilter`) ;
- un `WebFilter` s'applique à toutes les requêtes reçues par l'application (exemple : `JwtAuthFilter`) ;
- les filtres de route ne s'appliquent qu'à leur route (`RewritePath`, `SetPath`…).

`LoggingFilter` et `JwtAuthFilter` sont dans `gateway/filter/`, désactivés (`@Component` commenté).

## Comparaison entre configuration yml et code java
![api gateway routes yaml vs java code config.png](../../api%20gateway%20routes%20yaml%20vs%20java%20code%20config.png)
### Mise en place dans ce projet
- Module `gateway/` : Spring Cloud Gateway **server WebFlux** (réactif, Netty) sur le port **8080**. Spring Boot 4.2.0, contre 4.1.2 pour les autres modules.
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
  | `/eureka/main` | `http://localhost:8761` | `/` |

  Exemple : `GET http://localhost:8080/products/12` → `GET /api/v1/products/12` sur une instance de product-service. Les chemins `/api/v1/...` ne sont pas routés par la gateway.
- **Traces** : la gateway est échantillonnée à 100 %, car sa décision d'échantillonnage est propagée aux services. La propagation de la trace vers les services nécessite `spring-boot-starter-actuator` dans la gateway.
- **Circuit breaker** sur les routes product, user, order et `/eureka/main` (`gatewayBreaker`, Resilience4j réactif, réglages dans `gateway.yml`) : si le service ne répond pas (connexion refusée, délai dépassé) ou si le circuit est ouvert, la requête est redirigée vers `/<service>/fallback` (`FallbackController`), qui renvoie **503** « Order service is down. Please try again later. » (ou Product, User, Eureka). Une réponse 5xx du service n'est pas interceptée : le 503 d'order est transmis tel quel.
  - Le fallback accepte **toutes les méthodes** (`@RequestMapping`) : `forward:` conserve la méthode d'origine, et un `@GetMapping` répondait **405** à un `POST /cart`. Couvert par `FallbackControllerTest`.
  - **Retry** sur la route product : 3 nouvelles tentatives (GET et POST) en cas de connexion refusée, de délai dépassé ou de réponse 5xx. **L'ordre des filtres compte** : ils s'exécutent dans l'ordre de déclaration et chacun enveloppe les suivants. Sur la route product : rate limiter, circuit breaker, retry, réécriture. `.circuitBreaker(...)` doit être déclaré **avant** `.retry(...)`. Dans l'ordre inverse, le circuit breaker attrape le premier échec et renvoie le fallback sans aucun retry. Dans le bon ordre : 4 tentatives, puis un seul échec compté par le circuit breaker et le fallback 503. Couvert par `GatewayConfigTest`.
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
                        .circuitBreaker(c -> c.setName("gatewayBreaker").setFallbackUri("forward:/products/fallback"))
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
| Circuit breaker | **gateway** : routes product, user, order et `/eureka/main` | `gatewayBreaker` dans `gateway.yml` : fenêtre de 10 appels, ouverture à 50 % d'échecs à partir de 5 appels, 10 s ouvert, 3 appels d'essai | connexion refusée, délai dépassé (1 s par défaut) ou circuit ouvert → `forward:/<service>/fallback` → **503** (`FallbackController`) |
| Retry | **gateway** : route product | `.retry(...)` : 3 nouvelles tentatives, GET et POST | sur connexion refusée, délai dépassé ou 5xx ; le circuit breaker est déclaré avant le retry et ne compte donc qu'un échec après les 4 tentatives (voir le chapitre API Gateway) |
| Rate limiter | **gateway** : route product | `RequestRateLimiter` + `RedisRateLimiter(1, 1, 1)` : 1 requête par seconde, rafale de 1, clé = IP du client (`KeyResolver`) ; premier filtre de la route | requête refusée → **429 Too Many Requests** ; compteurs stockés dans **Redis** |
| Circuit breaker | **order** : `CartServiceImpl.addToCart` | `productService` dans `order-service.yml` (mêmes valeurs que la gateway) | `@CircuitBreaker` **sans fallback**, enveloppé par le retry ci-dessous ; circuit ouvert → `CallNotPermittedException` → fallback du retry → **503** immédiat, sans appel distant. Les erreurs métier sont ignorées (`ignoreExceptions`) : quelques 404 ne peuvent pas ouvrir le circuit pour tout le monde. État non visible dans `/actuator/health` (resilience4j 2.3.0 incompatible avec l'API health de Boot 4) |
| Retry | **order** : `CartServiceImpl.addToCart` | `@Retry(name = "retryBreaker", fallbackMethod = "addToCartFallback")` : `maxAttempts: 3`, `waitDuration: 1s`, `retryExceptions: ResourceAccessException` | erreur réseau : 3 tentatives espacées d'1 s, puis fallback → **503** ; erreur métier : un seul appel, 404/400 ; chaque tentative est loguée (« Adding product … to cart of user … ») |
| Rate limiter | **order** : `GET /message` (`MessageController`) | `@RateLimiter(name = "rateLimiter")` : `limitForPeriod: 1`, `limitRefreshPeriod: 4s`, `timeoutDuration: 0s` | 1 appel autorisé toutes les 4 s, les suivants refusés immédiatement ; le fallback (typé `RequestNotPermitted`) répond **429** « Service indisponible : RateLimiter 'rateLimiter' does not permit further calls » |

Points d'attention :
- **Deux niveaux de rate limiting.** Celui de la gateway ne protège que `/products/**`. `/message` n'est pas routé par la gateway : il faut l'appeler directement sur order (`:8083/message`), et c'est le rate limiter d'order qui s'applique. Avec `limitForPeriod: 1`, une rafale JMeter de 10 requêtes donne **1 succès et 9 refus** (2 et 8 quand la valeur était 2).
- **Périodes fixes côté Resilience4j.** Les périodes du rate limiter commencent à la création du limiteur : une rafale à cheval sur deux périodes peut obtenir le quota des deux. Côté gateway, `RedisRateLimiter` utilise un *token bucket*.
- **Statut des refus.** Les deux rate limiters répondent **429** : JMeter compte les refus directement sur le code HTTP.
- **Redis** : la gateway dépend de `spring-boot-starter-data-redis-reactive` et se connecte au Redis par défaut (`localhost:6379`, aucune propriété `spring.data.redis` dans `gateway.yml`). Redis est lancé par le `docker-compose.yaml` racine (service `redis`, conteneur `shop-redis`). Si Redis est injoignable, `RedisRateLimiter` laisse passer les requêtes.
- **Ordre retry / circuit breaker dans order.** Resilience4j enveloppe `Retry( CircuitBreaker( méthode ) )`. Le fallback doit être sur `@Retry` (l'extérieur) : posé sur `@CircuitBreaker`, il convertirait l'erreur réseau avant que le retry la voie, et il n'y aurait qu'une tentative. Les fallbacks sont **typés** (`ResourceAccessException`, `CallNotPermittedException`) : un fallback qui prend `Exception` transformerait aussi les erreurs métier en 503, et `retryExceptions` évite de réessayer une erreur métier qui ne changera pas.
- **Tests** (`OrderIntegrationTest`) : 3 tentatives puis 503 quand user-service est injoignable, 503 sans appel quand le circuit est ouvert, 404 et un seul appel quand le produit n'existe pas (erreur non comptée par le circuit breaker), 429 au 3e appel à `/message` (le profil `test` fixe `limitForPeriod: 2` et une période d'1 h pour éviter un changement de période en cours de test).
- **Pas de timeout** sur les clients HTTP d'order (`ProductClient`, `UserClient`). Le seul délai maximal est celui de la gateway (1 s, retries compris).
- **Pas encore utilisés** : bulkhead, cache, traitement asynchrone, retry et rate limiting sur les autres routes de la gateway.

## Communication asynchrone (RabbitMQ)

### Pourquoi ?
Au lieu que les services s'appellent directement (HTTP synchrone : l'appelant attend la réponse et échoue si la cible est en panne), ils passent par une **file de messages** gérée par un *broker*. Le producteur dépose le message et continue son travail ; le consommateur le traite quand il est disponible. Si le service cible est en panne, le message **reste dans la file** le temps qu'il revienne, puis il est traité.

- **Découplage** : le producteur ne connaît pas les consommateurs (ni leur adresse, ni leur nombre) ; on peut en ajouter sans le modifier.
- **Non bloquant** : la requête de l'utilisateur ne dépend plus du temps de traitement ni de la disponibilité des services en aval.
- **Scalabilité** : plusieurs instances d'un consommateur se partagent la même file (*competing consumers*) ; la file absorbe les pics de charge.
- **Tolérance aux pannes** : le message survit à l'arrêt du consommateur, à condition que la file soit *durable* et le message *persistant* (c'est le cas ici : files déclarées `durable`, messages persistants par défaut avec `RabbitTemplate`).
- Modèle naturel des architectures **serverless** et orientées événements (une fonction déclenchée par l'arrivée d'un message).
- **Contreparties** : cohérence à terme (le consommateur traite *plus tard*), livraison « au moins une fois » (un message peut être reçu deux fois : le traitement doit être idempotent), et un composant de plus à exploiter (le broker).

Autres solutions : **Amazon SQS** (Simple Queue Service, file managée d'AWS, souvent couplée à SNS pour le *fan-out*), Apache **Kafka** (journal d'événements distribué, rejouable), Azure Service Bus, Google Pub/Sub.

### Exchange, bindings, queue
![RabbitMQ exchange types.png](../../RabbitMQ%20exchange%20types.png)
```text
 producteur ──message + clé de routage──► EXCHANGE ──binding (clé / motif)──► QUEUE ──► consommateur
                                       (bureau de poste)                     (boîte aux lettres)
```
- L'**exchange** est le bureau de poste : il reçoit chaque message et applique une logique de routage. Un producteur publie toujours sur un exchange, jamais directement dans une file.
- Les **bindings** relient l'exchange aux files : ce sont les règles (clé ou motif de routage) qui envoient chaque message dans la ou les bonnes files.
- La **queue** stocke les messages jusqu'à leur consommation. Le **consumer** s'abonne (*subscribe*) à la file pour récupérer les messages ; il les acquitte (*ack*) une fois traités, sinon ils sont redistribués.
- Un message qu'aucun binding ne fait correspondre est **jeté sans erreur** (sauf option `mandatory` ou *alternate exchange*).

### Types d'exchange

| Type | Routage | Exemple |
|---|---|---|
| **direct** | vers la file dont la clé de binding est **égale** à la clé de routage | clé `order.created` → file liée avec `order.created` |
| **fanout** | **diffusion** à toutes les files liées, la clé est ignorée | un événement envoyé à la fois aux notifications, à l'analytique, à l'audit |
| **topic** | **motifs** sur une clé découpée par des points : `*` = exactement un mot, `#` = zéro ou plusieurs mots | `order.*` reçoit `order.created` et `order.cancelled` ; `order.#` reçoit aussi `order.payment.failed` |
| **headers** | sur des couples **clé-valeur des en-têtes** du message (`x-match: all` ou `any`), la clé de routage est ignorée | `type=order`, `region=eu` |

RabbitMQ fournit aussi un *default exchange* (direct, sans nom) où chaque file est liée avec son propre nom : publier avec la clé `order.queue` dépose directement dans cette file.

### Mise en place dans ce projet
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

Le service **notification** (`notification/`, port **8086**, Spring Boot 4.2.0, `spring-boot-starter-rabbitmq`) est autonome : sa configuration est dans son propre `application.yaml` (pas de config-server, pas d'Eureka, pas d'API HTTP). Lancement : `cd notification && ./mvnw spring-boot:run`.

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

## Observabilité (`loki/`)

| Outil | URL | Rôle |
|---|---|---|
| Grafana | http://localhost:3000 | Tableaux de bord (accès anonyme admin) |
| Prometheus | http://localhost:9090 | Métriques (`/actuator/prometheus` des 3 services, toutes les 3 s) |
| Loki (gateway) | http://localhost:3100 | Logs, stockage `filesystem` (volume `loki-data`) |
| Alloy | http://localhost:12345 | Collecte des logs (fichiers `logs/*.log` + conteneurs Docker) → Loki (tenant `tenant1`) |
| Zipkin | http://localhost:9411 | Traces distribuées |

- **Logs** : chaque service écrit `logs/<nom>-service.log` avec rotation par taille et par date (le motif d'archive doit contenir `%i`).
![img.png](img.png)
- **Grafana** : datasources Loki et Prometheus provisionnées depuis `loki/datasources/datasources.yml` (Prometheus a l'uid fixe `prometheus`). Les dashboards sont importés depuis l'interface et conservés dans le volume `grafana-data`. Pour un dashboard grafana.com (ex. 4701 « JVM (Micrometer) »), remplacer `${DS_PROMETHEUS}` par `prometheus` dans le JSON Model si l'import ne demande pas la datasource.
- **Traces** : échantillonnage à 100 % dans les quatre applications, envoi vers Zipkin. La gateway doit elle aussi être à 100 % : sa décision d'échantillonnage est propagée aux services en aval (avec le défaut de 10 %, 9 requêtes sur 10 passées par la gateway ne seraient tracées nulle part). Dans Zipkin, filtrer par service ou par nom de span.
- **Bruit exclu du tracing** (`config/ObservationConfig` dans chaque application) :
  - les requêtes `/actuator/**` (Prometheus les appelle toutes les 3 s) ;
  - les observations Spring Security sans vraie requête parente (sinon chaque appel actuator exclu laisserait deux traces orphelines « security filterchain ») ;
  - les appels du client Eureka au serveur (`/eureka/**` : heartbeat et récupération du registre toutes les 30 s), y compris depuis la gateway.
- le tracing permet d'afficher chaque requete d'un workflow dans des microservices pour savoir quel service fait quoi : span id execution du microservice - trace id execution de toute la requete
  ![img_3.png](img_3.png)
- Les appels order → product/user sont dans la même trace que la requête d'origine : le builder `RestClient` load-balancé (`order/config/ObservatoryConfiguration`) reçoit l'`ObservationRegistry`, chaque appel devient un span client enfant et les en-têtes de trace sont propagés. Exemple pour `POST /api/v1/orders` : span serveur order → span client `GET /api/v1/users/{id}` → span serveur user-service.

## Tests

```bash
cd <module> && ./mvnw test                     # unitaires + intégration (Docker requis)
./mvnw -Dtest=CartServiceTest test             # une classe
```

- Unitaires (Mockito), tranches web (`@WebMvcTest`), intégration/E2E (`@SpringBootTest` + Testcontainers PostgreSQL / MongoDB, profil `test`, sans config-server).
- Dans `order`, chaque `@SpringBootTest` désactive le client de configuration (`spring.cloud.config.enabled=false`) : sinon un config-server lancé en local est importé et remplace la configuration de test.
- Dans `order`, `ProductClient` et `UserClient` sont mockés : product-service et user-service n'ont pas besoin de tourner. `RabbitTemplate` est aussi mocké : pas besoin de RabbitMQ (l'envoi de l'événement est vérifié dans `OrderServiceTest`).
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

## À venir / points ouverts
- API gateway : authentification JWT (`JwtAuthFilter` présent mais désactivé, validation du token à écrire).
- Sécurité : les endpoints API et actuator (dont `shutdown`) sont en `permitAll`.
- Résilience des appels inter-services : timeouts, `ignoreExceptions` pour que les erreurs métier (404, 400) ne comptent pas comme des échecs du circuit breaker, étendre le circuit breaker aux autres appels distants (lecture du panier, commande), un breaker par service distant.
- Le contrôle de stock à l'ajout au panier ne tient pas compte de la quantité déjà dans le panier.
