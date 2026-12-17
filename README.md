# Online migration of PostgreSQL to a managed service

Artifact of the bachelor's thesis *Unterbrechungsfreie Live-Migration von PostgreSQL-Datenbanken:
Entwurf und Evaluation von Migrationsverfahren nach dem Design-Science-Research-Ansatz*
(Sebastian Schießl, IU Internationale Hochschule, B.Sc. Informatik, 2026).

The thesis designs, in three iterations, a procedure that migrates a PostgreSQL database under
load to Azure Database for PostgreSQL (Flexible Server) and evaluates every iteration against a
catalogue of requirements:

| Iteration | Approach | Script |
| --- | --- | --- |
| I0 | Dump and restore (status quo, offline) | [`migration/i0-dump-restore.sh`](migration/i0-dump-restore.sh) |
| I1 | Native logical replication | [`migration/i1-logical-replication.sh`](migration/i1-logical-replication.sh) |
| I2 | Debezium, Kafka, Debezium JDBC sink | [`migration/i2-debezium-jdbc-sink.sh`](migration/i2-debezium-jdbc-sink.sh) |
| I3a | Debezium, Kafka, own consumer, short write freeze | [`migration/i3a-debezium-consumer.sh`](migration/i3a-debezium-consumer.sh) |
| I3b | Debezium, Kafka, own consumer, no write freeze before the switch | [`migration/i3b-debezium-consumer.sh`](migration/i3b-debezium-consumer.sh) |

This repository is a **snapshot at the time the thesis was submitted** (tag `v1.0-thesis`, archived
on Zenodo: [doi:10.5281/zenodo.25344975](https://doi.org/10.5281/zenodo.25344975)). It
brings together the repositories the prototype was developed in; their history is not included.

## Contents

| Folder | What it is | Original repository, commit |
| --- | --- | --- |
| [`migration/`](migration/) | Scripts of the iterations, runner of the experiments, analysis (`lib/runfigures.py`, `lib/analyse-series.py`), design of I3 ([`docs/i3-design.md`](migration/docs/i3-design.md)), findings ([`docs/findings.md`](migration/docs/findings.md)), Kafka Connect image | tool-migration `5758062` |
| [`consumer/`](consumer/) | Own consumer of iteration 3: applies whole source transactions in commit order | service-migration-consumer `6152991` |
| [`sample-app/service-mailbox/`](sample-app/service-mailbox/) | Sample application (mail service) whose database is migrated, incl. the write freeze | service-mailbox `2b734f8` |
| [`sample-app/service-administration/`](sample-app/service-administration/) | Load generator, seed of the test data, consistency check (K1, K2) and check of acknowledged writes (K3) | service-administration `31d8d92` |
| [`sample-app/app-mailbox/`](sample-app/app-mailbox/), [`sample-app/app-administration/`](sample-app/app-administration/) | Web pages of both services | app-mailbox `7e3d23e`, app-administration `4802aa7` |
| [`sample-app/api-contracts/`](sample-app/api-contracts/) | OpenAPI contracts (the `contracts/` folders of the services link here) | lib-api-contracts `f9d6bb1` |
| [`infrastructure/terraform/`](infrastructure/terraform/) | Test environment on Azure: source and target subscription, shared registry, modules | tf-az-proto-source `b0a8d89`, tf-az-proto-target `a2f787e`, tf-az-shared `25de146`, tf-module-az-* (tags as referenced) |
| [`infrastructure/argocd/`](infrastructure/argocd/) | Deployments of both clusters (GitOps), migration router, Kafka Connect, consumer | argocd-proto `b192385` |
| [`results/`](results/) | Measurements of the final (summative) series, 1 GB and 10 GB, as used in Chapter 6 of the thesis | – |

## Measurements

[`results/README.md`](results/README.md) describes the format (in German). The runs of the final
series were made with tool-migration `2f5a7fc`; the tables of the thesis were produced with the
analysis in this snapshot (`5758062`, which only adds the threshold of 5 s for B3 and
documentation). `results/analysis-*.md` still rate V2 with the threshold of 30 s; the thesis uses
0 s (see Chapter 4.2 of the thesis).

## Notes

- **Identifiers replaced.** Subscription, tenant, client and object IDs of Azure and Entra ID are
  replaced by placeholders (`0000000n-0000-4000-8000-00000000000n`), also in resource names that
  contain the first eight characters of a subscription ID and in the measurements. The built-in
  role ID of AcrPull is unchanged. A contact address and an SSH public key are replaced as well.
- **Not runnable as is.** The environment needs two Azure subscriptions, a Kafka cluster
  (Confluent Cloud), a tailnet (Tailscale) and Entra ID groups that were managed in repositories
  not included here (tf-az-management, tf-entra-id, tf-tailscale, tf-confluent, gh-workflows).
  The CI workflows of the original repositories are removed. Links in the READMEs of the folders
  may still point to the original, private repositories; their contents are the folders above.

## License

[Apache License 2.0](LICENSE).
