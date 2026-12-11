# Database migrations

Flyway applies these scripts in version order under the `prod` profile. The `dev` profile skips them and
bootstraps from `../init.sql` instead.

## History worth knowing

- Versions 11 and 12 once existed twice, which stops Flyway from starting. The management-plane scripts moved
  to `V25`/`V26` and every script after them moved up, so that `V25`+ run after the scripts that were already
  applied to databases managed by Flyway (those stop at `V24`).
- `V28` creates `outbox_message` and `V31` adds the `job_vectors` columns the entities use. Both used to exist
  only in `init.sql`, so a database built from migrations alone could not start.

## Existing databases

- **Managed by Flyway (history up to `V24`)**: nothing to do; the new scripts apply in order.
- **Built from `init.sql`, no schema history table**: set `FLYWAY_BASELINE_VERSION` to the version `init.sql`
  represents (default: the newest script). Flyway then records that baseline and applies only later scripts.
  `FLYWAY_BASELINE_ON_MIGRATE=false` turns this off.
- **Empty database**: all scripts run.

`FlywayMigrationCompatibilityTest` exercises all three cases and compares the migrated columns with `init.sql`.
When you add a script, add the same change to `init.sql` and raise the default of `FLYWAY_BASELINE_VERSION` in
`application-prod.yml`; the test fails if you forget.
