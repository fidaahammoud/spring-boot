# Microservices With Spring Cloud Consul Demo Project [![Twitter](https://img.shields.io/twitter/follow/piotr_minkowski.svg?style=social&logo=twitter&label=Follow%20Me)](https://twitter.com/piotr_minkowski)

[![CircleCI](https://circleci.com/gh/piomin/sample-spring-cloud-consul.svg?style=svg)](https://circleci.com/gh/piomin/sample-spring-cloud-consul)

[![SonarCloud](https://sonarcloud.io/images/project_badges/sonarcloud-black.svg)](https://sonarcloud.io/dashboard?id=piomin_sample-spring-cloud-consul)
[![Bugs](https://sonarcloud.io/api/project_badges/measure?project=piomin_sample-spring-cloud-consul&metric=bugs)](https://sonarcloud.io/dashboard?id=piomin_sample-spring-cloud-consul)
[![Coverage](https://sonarcloud.io/api/project_badges/measure?project=piomin_sample-spring-cloud-consul&metric=coverage)](https://sonarcloud.io/dashboard?id=piomin_sample-spring-cloud-consul)
[![Lines of Code](https://sonarcloud.io/api/project_badges/measure?project=piomin_sample-spring-cloud-consul&metric=ncloc)](https://sonarcloud.io/dashboard?id=piomin_sample-spring-cloud-consul)

In this project I'm demonstrating you how to use Hashicorp's **Consul** as a discovery and configuration server with [Spring Cloud Consul](https://spring.io/projects/spring-cloud-consul) and other Spring Cloud projects for building microservice-based architecture.

## Quick Start with Docker Compose (recommended)

The whole system (Consul + gateway + 4 microservices) runs with Docker Compose.
You only need Docker Engine and the Docker Compose v2 plugin; Java and Maven are not required.

```bash
cp .env.example .env
# put three different random UUIDs into .env (e.g. generated with `uuidgen`), see installation.md
docker compose up --build        # build and start everything
docker compose down              # stop and remove the containers (Consul data is kept)
```

| What | URL |
|---|---|
| Application (API gateway) | http://localhost:8080, e.g. `curl localhost:8080/customer/withAccounts/1` |
| Consul Web UI | http://localhost:8500/ui (log in with `CONSUL_MANAGEMENT_TOKEN` from `.env`) |

📘 **[installation.md](installation.md)**: setup, configuration, commands, logs, volumes and troubleshooting.
🏗️ **[architecture.md](architecture.md)**: architecture, service communication, Docker containers, networks, volumes and diagrams.

## Getting Started (without Docker Compose)
1. To build and run sample applications you need to have Maven, JDK 21+ and Docker. However, the simplest way to start with it is through any IDE like Intellij or Eclipse.
2. First, you have to run Consul on Docker container (the old `consul` image on Docker Hub is deprecated; use the official `hashicorp/consul` image)
```
$ docker run -d --name consul-1 -p 8500:8500 -e CONSUL_BIND_INTERFACE=eth0 hashicorp/consul:1.22.7
```
3. Then you can compile your application with Maven `mvn clean install` command and using `java -jar ...` command. Or you can just build it and run using your IDE. No `server.port` is configured, so every application listens on port 8080 by default: when running several of them on one machine, start each one with a different port, e.g. `java -jar target/account-service-1.2.jar --server.port=8081`.

## Architecture
Our sample microservices-based system consists of the following modules:
- **gateway-service** - a module that uses Spring Cloud Gateway for running Spring Boot application that acts as a proxy/gateway in our architecture.
- **account-service** -  a module containing the first of our sample microservices that allows to perform CRUD operation on in-memory repository of accounts
- **customer-service** - a module containing the second of our sample microservices that allows to perform CRUD operation on in-memory repository of customers. It communicates with account-service.
- **product-service** - a module containing the third of our sample microservices that allows to perform CRUD operation on in-memory repository of products.
- **order-service** - a module containing the fourth of our sample microservices that allows to perform CRUD operation on in-memory repository of orders. It communicates with all other microservices.

The following picture illustrates the architecture described above.

<img src="https://piotrminkowski.files.wordpress.com/2019/11/microservices-consul-1-1.png" title="Architecture"><br/>

When running sample applications we can test more advanced scenario. We may leverage **Zone Affinity** mechanism to prefer communication inside a single zone. We can also start a cluster of Consul modes started locally on Docker containers. Here's the picture illustrating such an architecture:

<img src="https://piotrminkowski.files.wordpress.com/2019/11/microservices-consul-2.png" title="Architecture"><br/>

## Description
Detailed description can be found here: [Microservices with Spring Boot, Spring Cloud Gateway and Consul Cluster](https://piotrminkowski.com/2019/11/06/microservices-with-spring-boot-spring-cloud-gateway-and-consul-cluster/)
