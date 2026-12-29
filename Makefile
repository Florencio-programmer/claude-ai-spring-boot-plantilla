.PHONY: env dev down test

env: ## genera .env con secretos aleatorios (si ya existe, se conserva)
	@test -f .env || { for v in PERSONS_READER_SECRET PERSONS_WRITER_SECRET GRAFANA_PASSWORD; do echo "$$v=$$(openssl rand -hex 16)"; done > .env; echo ".env creado"; }

dev: env ## reconstruye al guardar; Ctrl-C baja el stack
	@trap 'docker compose down' EXIT; trap 'exit 130' INT TERM; skaffold dev --cache-artifacts=false --kube-context docker-desktop --trigger=polling

down:
	docker compose down

test: ## Maven con Java 25 dentro de Docker
	docker run --rm -v "$(CURDIR)":/w -v maven-repo:/root/.m2 -w /w maven:3.9-eclipse-temurin-25 mvn -B verify
