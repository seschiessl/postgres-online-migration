<script setup lang="ts">
import { reactive, ref } from "vue";
import { toast } from "vue-sonner";
import { api, ApiError, send, type DatabaseStats, type SeedRun } from "@/api/client";
import { usePolling } from "@/composables/usePolling";
import { formatBytes, formatNumber, formatSpan, formatTime } from "@/lib/format";
import DatabaseCard from "./DatabaseCard.vue";
import ResetDialog from "./ResetDialog.vue";
import SeedDialog from "./SeedDialog.vue";
import StatusBadge from "./StatusBadge.vue";
import { Button } from "@/components/ui/button";
import { Checkbox } from "@/components/ui/checkbox";
import { Label } from "@/components/ui/label";
import { Card, CardContent, CardDescription, CardHeader, CardTitle } from "@/components/ui/card";
import { Table, TableBody, TableCell, TableHead, TableHeader, TableRow } from "@/components/ui/table";

/** The service of an environment knows the databases that are configured for it (usually one): the others answer with an error. */
const ALIASES = ["source", "target"];

const exact = ref(false);
const stats = reactive<Record<string, { stats?: DatabaseStats; error?: string }>>({});
const runs = ref<SeedRun[]>([]);
const seeding = ref<string | null>(null);
const resetting = ref<string | null>(null);

// A database that the service is not connected to answers 404 once and is not asked again (a reload of the page asks again).
const notConfigured = new Set<string>();

async function loadStats(alias: string) {
  if (notConfigured.has(alias)) return;
  try {
    const data = await send(() => api.GET("/databases/{alias}/stats", { params: { path: { alias }, query: { exact: exact.value } } }));
    stats[alias] = { stats: data };
  } catch (e) {
    if (e instanceof ApiError && e.status === 404) notConfigured.add(alias);
    stats[alias] = { error: e instanceof Error ? e.message : String(e) };
  }
}

async function loadAll(): Promise<number> {
  await Promise.all(ALIASES.map(loadStats));
  runs.value = (await send(() => api.GET("/seed-runs"))).slice().sort((a, b) => (b.startedAt ?? "").localeCompare(a.startedAt ?? ""));
  return runs.value.some((r) => r.status === "running" || r.status === "queued") ? 2000 : 10000;
}
const { refresh } = usePolling(loadAll);

async function cancel(run: SeedRun) {
  try {
    await send(() => api.DELETE("/seed-runs/{runId}", { params: { path: { runId: run.id } } }));
    toast.success("Seed run is being cancelled");
    refresh();
  } catch (e) {
    toast.error(e instanceof Error ? e.message : String(e));
  }
}

const rows = (r: SeedRun) => Object.values(r.rowsWritten ?? {}).reduce((a, b) => a + b, 0);
</script>

<template>
  <div class="grid gap-6">
    <div class="flex flex-wrap items-center justify-between gap-2">
      <p class="text-sm text-muted-foreground">
        The databases that this administration service is connected to. Seed fills an empty database with generated data, reset empties it.
        The row counts are estimates from the statistics of PostgreSQL, which lag behind a seed or a reset: tick exact for the real numbers.
      </p>
      <div class="flex items-center gap-2">
        <Checkbox id="exact" :model-value="exact" @update:model-value="(v) => { exact = v === true; refresh(); }" />
        <Label for="exact" class="text-sm text-muted-foreground">exact row counts (reads the tables, slow when large)</Label>
      </div>
    </div>

    <div class="grid gap-4 lg:grid-cols-2">
      <DatabaseCard
        v-for="alias in ALIASES"
        :key="alias"
        :alias="alias"
        :stats="stats[alias]?.stats"
        :error="stats[alias]?.error"
        @seed="seeding = alias"
        @reset="resetting = alias"
      />
    </div>

    <Card>
      <CardHeader>
        <CardTitle>Seed runs</CardTitle>
        <CardDescription>Data is generated inside PostgreSQL, in parallel; the same seed and profile give the same database.</CardDescription>
      </CardHeader>
      <CardContent>
        <p v-if="!runs.length" class="text-sm text-muted-foreground">No seed run since the service started.</p>
        <Table v-else>
          <TableHeader>
            <TableRow>
              <TableHead>Database</TableHead>
              <TableHead>Status</TableHead>
              <TableHead>Started</TableHead>
              <TableHead>Duration</TableHead>
              <TableHead class="text-right">Rows</TableHead>
              <TableHead class="text-right">Written</TableHead>
              <TableHead />
            </TableRow>
          </TableHeader>
          <TableBody>
            <TableRow v-for="run in runs" :key="run.id">
              <TableCell class="font-medium">{{ run.database }}</TableCell>
              <TableCell>
                <StatusBadge :status="run.status" />
                <span v-if="run.error" class="ml-2 text-xs text-destructive">{{ run.error }}</span>
              </TableCell>
              <TableCell>{{ formatTime(run.startedAt) }}</TableCell>
              <TableCell>{{ formatSpan(run.startedAt, run.finishedAt) }}</TableCell>
              <TableCell class="text-right tabular-nums">{{ formatNumber(rows(run)) }}</TableCell>
              <TableCell class="text-right tabular-nums">{{ formatBytes(run.bytesWritten) }}</TableCell>
              <TableCell class="text-right">
                <Button v-if="run.status === 'running' || run.status === 'queued'" variant="outline" size="sm" @click="cancel(run)">Cancel</Button>
              </TableCell>
            </TableRow>
          </TableBody>
        </Table>
      </CardContent>
    </Card>

    <SeedDialog v-if="seeding" :alias="seeding" @close="seeding = null" @started="refresh()" />
    <ResetDialog v-if="resetting" :alias="resetting" @close="resetting = null" @done="refresh()" />
  </div>
</template>
