# Messdaten der Migrationsläufe

Schnittstelle zwischen dem Prototyp (`../tool-migration`) und der Thesis. Die Messdaten
entstehen im Prototyp und bleiben dort (`tool-migration/results/`, nicht in Git); für
Kap. 6 werden die Läufe der abschließenden Serie hierher kopiert und die Tabellen mit
`lib/analyse-series.py` erzeugt. Die Kennzahlen prüfen die Anforderungen aus Kap. 4.2.
Das Format ist das des Prototyps (Entscheidung 26.11.2026); maßgeblich für jede Kennzahl ist
`tool-migration/lib/runfigures.py`, die Begründung steht in
`tool-migration/docs/audit-against-thesis.md`.

## Ablage

```
ergebnisse/
  series-<zeit>/               eine Serie von run-series.sh, z. B. series-20261127T080000Z/
    meta.txt                   was gelaufen ist: Iterationen, Runden, Größe, Last, Seeds,
                               Version von tool-migration, SKU, Version und Speicher der Server
    summary.csv                eine Zeile je Lauf (lib/run-summary.py)
    series.log                 Ausgabe der Serie
    runs/<zeit>-<iteration>-<lastlauf>/
      lauf.json                Aufbau des Laufs (siehe unten)
      anfragen.csv             jede Anfrage des Lastgenerators
      ereignisse.csv           Phasen des Laufs
      verzoegerung.csv         Verzögerung der Replikation in Zeit (Probe, jede Sekunde)
      wal.csv                  WAL-Rückhalt des Slots, jede Sekunde
      replikation.csv          was die Iteration zusätzlich misst (alle 10 s)
      konsistenz.csv           Konsistenzprüfung nach dem Umschalten
      zusatz.csv               weitere Werte des Laufs (Notizen des Skripts)
      verification.json        Prüfung der bestätigten Schreibvorgänge (K3)
      run.json                 Lastlauf mit Zusammenfassung des Lastgenerators
      migration.log            Ausgabe des Migrationsskripts
      abgebrochen              nur bei einem Abbruchlauf (B2)
```

Iterationen: `i0` (Dump/Restore, Ausgangsniveau, je Datenmenge ein Lauf), `i1`, `i2`, `i3a`,
`i3b`. Datenmengen: `1gb` (1000 Nutzer, real etwa 1,5 GB) und `10gb` (7000 Nutzer, real etwa
10,2 GB), je eine Serie.

Allgemein: CSV mit Kopfzeile, Komma als Trenner, Punkt als Dezimalzeichen, UTF-8;
Zeitstempel in UTC nach ISO 8601 mit Millisekunden (`2026-11-24T14:03:12.345Z`).

## Dateien

**`lauf.json`** – Aufbau des Laufs: Iteration, Lastlauf, Rate, Dauer vor und nach der
Migration, Last-Seed, Haltezeit der laufenden Replikation, Abbruchpunkt, Commit von
tool-migration (und ob es lokale Änderungen gab), PostgreSQL-Version beider Server,
Datenbankgröße beider Seiten und freier Speicher der Quelle zu Beginn (Azure-Metrik
`storage_free`, für B1), Images aller Deployments beider Cluster.

**`anfragen.csv`** – eine Zeile je Anfrage des Lastgenerators

| Spalte | Inhalt |
|---|---|
| `zeit_utc` | geplanter Start der Anfrage (offene Last) |
| `typ` | `lesen` oder `schreiben` |
| `endpunkt` | aufgerufene Funktion der Anwendung |
| `status` | `ok` oder `fehler` |
| `latenz_ms` | Antwortzeit ab dem geplanten Start |
| `fehlercode` | leer, HTTP-Status, `timeout` (Zeitlimit 5 s), `io` oder `limit` |
| `datenbank` | `quelle` oder `ziel` (aus dem Header `X-Database` der Antwort) |
| `datensatz_id` | bei Schreibzugriffen: Schlüssel des geschriebenen Datensatzes |

**`ereignisse.csv`** – Phasen des Laufs, vom Verwaltungsdienst beim Eintreffen gestempelt:
`lauf_start`, `anfangskopie_start`, `anfangskopie_ende`, `schreibstopp`, `lag_null`,
`umschalten_start`, `umschalten_ende`, `trigger_entfernt` (nur I3b), `lauf_ende`, `abbruch`;
Spalten `zeit_utc`, `ereignis`, `details`.

**`verzoegerung.csv`** – eine Zeile je Zeile von `migration.marker` (Probe jede Sekunde, dazu
Start-, End- und Heartbeat-Marker von I3): `name`, `erstellt_utc` (Zeit der Quelle),
`angekommen_utc` (Zeit des Ziels beim Eintreffen), `verzoegerung_ms`.

**`wal.csv`** – Zustand des Replikationsslots jede Sekunde: `zeit_utc`, `wal_status`,
`lag_bytes`, `zurueckgehalten_bytes`.

**`konsistenz.csv`** – eine Zeile je Tabelle: `tabelle`, `zeilen_quelle`, `zeilen_ziel`,
`pruefsumme_quelle`, `pruefsumme_ziel`, `fehlende_schluessel`, `zusaetzliche_schluessel`,
`fk_verletzungen`, `sequenz_ok` (`ja`/`nein`), `ergebnis` (`ok`/`abweichung`),
`ausgeschlossene_schluessel` (I3b: Zeilen, die die Anwendung nach dem Umschalten am Ziel
geschrieben hat). Gelesen wird das Ziel im Snapshot vom Ende der Migration.

## Abgeleitete Kennzahlen (Kap. 3.3)

- **Ausfallzeit (Schreiben):** Summe der Zeitfenster, in denen Schreibanfragen fehlschlagen
  oder das Zeitlimit überschreiten; ein Fenster beginnt mit einer fehlgeschlagenen und endet
  mit der nächsten erfolgreichen Schreibanfrage.
- **Fehlgeschlagene Anfragen:** Anzahl und Anteil, getrennt nach Lesen und Schreiben, nach
  Fehlercode und danach, ob sie außerhalb der Umschaltung lagen (V2).
- **Phasen:** vor der Migration, Anfangskopie, laufende Replikation (Haltezeit 120 s nach der
  Anfangskopie), Umschaltung, Betrieb auf dem Ziel (bis zum Ende der Last; die
  Konsistenzprüfung läuft danach).
- **Antwortzeit:** Median, 95. und 99. Perzentil je Phase; **Durchsatz:** erfolgreiche Anfragen
  pro Sekunde je Phase; P1 vergleicht Anfangskopie und laufende Replikation mit der Phase davor.
- **Replikationsverzögerung:** aus `verzoegerung.csv` im Zeitverlauf, Maximum je Phase, Dauer
  bis dauerhaft unter 5 s (P2), Aufholen nach dem Schreibstopp (`schreibstopp` bis `lag_null`).
- **WAL-Rückhalt:** Maximum aus `wal.csv`, auch als Anteil am freien Speicher zu Beginn (B1).
- **Konsistenz:** K1, K2, K4, K5 aus `konsistenz.csv`; K3 aus `verification.json`.
- **Erfüllt:** je Anforderung und Lauf ja/nein; eine Anforderung gilt als erfüllt, wenn ihr
  Prüfkriterium in allen Läufen eingehalten ist (V1 an den Medianen zweier Datenmengen).

## Abschließende Serie (summative Evaluation, 26.–27.11.2026)

Alle Läufe mit tool-migration `2f5a7fc`; Auswertung mit `lib/analyse-series.py` (B3 mit der Schwelle 5 s, tool-migration #37).

| Verzeichnis | Inhalt |
|---|---|
| `series-20261126T034633Z/` | 1 GB: 5 Runden I1–I3b, I0 einmal (21 Läufe) |
| `series-20261126T082000Z/` | 1 GB: je ein Abbruchlauf I1–I3b (B2) |
| `series-20261126T090615Z/` | 10 GB: Runden 1–4 und I1 aus Runde 5 abgebrochen (17 Läufe; der abgebrochene Lauf ohne Zeile in `summary.csv`, Ursache: Verbindung des steuernden Rechners) |
| `series-20261127T021732Z/` | 10 GB: Runde 5 fortgesetzt (I1–I3b, 4 Läufe) |
| `analysis-1gb.md`, `analysis-10gb.md` | Tabellen der Auswertung (Anforderungen je Iteration, Ausfallzeit, Konsistenz, Verzögerung und WAL, Antwortzeiten je Phase). V2 dort noch mit der Schwelle 30 s und R2 ohne Bewertung; maßgeblich für die Thesis ist V2 = 0 s (Entscheidung 13.12.2026, Kap. 4.2 und 6.1) |
| `runs-*.csv`, `stats-*.csv` | eine Zeile je Lauf bzw. je Iteration und Kennzahl (Median, Min, Max, Quartile) |

Die `summary.csv` der Serien sind mit der aktuellen Auswertung neu erzeugt (27.11.2026). Befunde: `tool-migration/docs/findings.md`, Abschnitt „Final series“.
`final-runs.log` ist die Ausgabe des steuernden Skripts über die ganze Serie (aus `tool-migration/results/final/`).

## Formative Läufe (22.–26.11.2026)

`formativ/` ist eine unveränderte Kopie der übrigen Verzeichnisse aus `tool-migration/results/`
(Stand 11.12.2026, vor dem Abbau der Azure-Umgebung): Einzelläufe `<zeit>-<iteration>-<lastlauf>/`
(Rauch- und Probeläufe von I0, I1, I3b), Serien `series-<zeit>/` aus der Entwicklung von I1–I3b
und `probe/` (Testläufe der Skriptversion der abschließenden Serie). Die Skriptversion wechselt zwischen
den Läufen (siehe `meta.txt` bzw. `run.json`); die Kennzahlen sind daher nicht direkt mit der
abschließenden Serie vergleichbar. Sie belegen den Weg dorthin (Forschungstagebuch, Kap. 6 „Hürden“).
