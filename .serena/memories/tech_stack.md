# Tech Stack

## Backend (`backend/pom.xml`)
- Java 25 (`maven.compiler.release=25`), Maven >=3.9.6 (enforced).
- Spring Boot 3.5.16, Spring MVC, Spring Security, Spring AMQP, Spring Data JPA.
- Hibernate 6.6.56.Final + `hibernate-vector` + `pgvector` 0.1.6; PostgreSQL JDBC 42.7.4; Flyway (prod only).
- Lombok 1.18.46, MapStruct 1.6.3, JJWT 0.13.0, ShedLock 6.10.0 (Redis), MinIO 8.5.17, springdoc-openapi 2.8.5.
- PDF/DOC: OpenPDF 2.4.0, PDFBox 3.0.8, iText 5.5.13.6, documents4j/jodconverter (LibreOffice).
- Tests: JUnit 5, Mockito, AssertJ 3.27.7, ArchUnit 1.5.0, JaCoCo 0.8.15, OWASP dependency-check 12.2.2 (nightly CI only).

## Frontend (`frontend/package.json`)
- Node >=20.11.0, npm >=10.2.0; TypeScript ~5.9.3 (strict), Vite ^7.3.6.
- React ^19.3.0, react-router-dom ^7.18.3, Zustand ^5.0.12, TanStack-free (plain hooks/stores).
- Tailwind CSS ^3.4.19 + shadcn/ui (Radix primitives, CVA, tailwind-merge), lucide-react, sonner, recharts.
- react-hook-form ^7.70 + zod ^4.3.5, axios ^1.14, i18next ^26 + react-i18next ^17.
- Vitest ^3.2.7 + @testing-library/react + happy-dom; Playwright 1.61.1 (acceptance); ESLint 9 + Prettier 3.5.

## AI Service (`ai-service/requirements*.txt`)
- Python 3.11; FastAPI 0.141.1, Uvicorn 0.52.4, Pydantic 2.13.5.
- LiteLLM 1.61.11 (+ tenacity 8.4.1, google-auth 2.53.0); sentence-transformers 3.4.1 (CPU PyTorch wheel index in requirements.txt).
- pika 1.4.1 (RabbitMQ), redis[hiredis]>=5.0.0, boto3>=1.35.0 (MinIO S3), httpx 0.28.1.
- LightGBM 4.6.0, scikit-learn 1.9.0, numpy 1.26.4, APScheduler 3.10.4, pypdf 5.3.0, Playwright 1.55.0.
- Dev tools (`requirements-dev.txt` + requirements): Ruff 0.8.4, Black 24.10.0, pytest 8.3.4, pytest-asyncio 0.26.0, pytest-timeout 2.3.1, pytest-cov, respx.

## Infrastructure
- PostgreSQL 15 + pgvector (`ankane/pgvector`), RabbitMQ 3.13-management, Redis 7-alpine, MinIO (`RELEASE.2024-01-16`), Nginx (frontend container, port 8080).

## Local Host Quirks (Linux)
- Default `JAVA_HOME` points to JDK 21 (`/usr/lib/jvm/jdk-21.0.9-oracle-x64`), which fails backend Maven enforcer. Always use `JAVA_HOME=/usr/lib/jvm/java-25-openjdk` for `mvn`.
- Host `python3` is 3.14.8; no system `python3.11`. Use `uv` (`uv venv --python 3.11 .venv` inside `ai-service/`; CPython 3.11.15 is already installed under `~/.local/share/uv/python/`).
- Host Node is v24.x (compatible with `>=20.11.0`).
