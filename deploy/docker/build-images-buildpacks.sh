#!/usr/bin/env bash

cd ../..

cd eureka && mvn spring-boot:build-image -DskipTests && cd ..
cd gateway && mvn spring-boot:build-image -DskipTests && cd ..
cd config-server && mvn spring-boot:build-image -DskipTests && cd ..
cd order && mvn spring-boot:build-image -DskipTests && cd ..
cd user && mvn spring-boot:build-image -DskipTests && cd ..
cd product && mvn spring-boot:build-image -DskipTests && cd ..
cd notification && mvn spring-boot:build-image -DskipTests && cd ..
