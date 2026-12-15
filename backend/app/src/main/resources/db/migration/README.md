# Database migrations

Every profile applies these scripts in version order through `SchemaUpgrader`, which recognizes an existing
database from its catalog before writing anything. A new volume is bootstrapped from `../init.sql` and then
adopted. Supported starting states and recovery are described in
[the deployment guide](../../../../../../../docs/deployment/DOCKER_DEPLOY.md#database-initialization-vs-migration).

## History worth knowing

- Versions 11 and 12 once existed twice, which stops Flyway from starting. The management-plane scripts moved
  to `V25`/`V26` and every script after them moved up, so that `V25`+ run after the scripts that were already
  applied to databases managed by Flyway (those stop at `V24`).
- `V28` creates `outbox_message` and `V31` adds the `job_vectors` columns the entities use. Both used to exist
  only in `init.sql`, so a database built from migrations alone could not start.

- `V34` adds permanent account purge. It blocks the previous release from claiming outbox messages (a
  `PROCESSING` row needs a claim id), so upgrade every backend replica together with the schema.
- `V33` repairs databases that the former production default baselined at `V32` without running `V25`+.

## Adding a migration

1. Add the script and the same change to `../init.sql`. Never edit a published script.
2. Regenerate the recognized schema states and commit the result:
   `mvn -pl app -am test -Dtest=KnownSchemasTest -Dsurefire.failIfNoSpecifiedTests=false -Dschema.manifest.write=true`
3. `KnownSchemasTest` records the new version for migrated databases (`f<N>`), which is what the current
   `init.sql` must equal. A state that only an older `init.sql` can produce must be added to that test with its
   snapshot; never mark a database as having a structure it does not have.
4. Extend `AiChatSchemaHealthIndicator` when the application cannot run without the new objects.
