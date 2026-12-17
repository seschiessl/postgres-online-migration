<script setup lang="ts">
import { ref } from "vue";
import { api, send, type LoadRun } from "@/api/client";
import { usePolling } from "@/composables/usePolling";
import { formatNumber, formatSpan, formatTime, percent } from "@/lib/format";
import LoadRunDetail from "./LoadRunDetail.vue";
import LoadRunDialog from "./LoadRunDialog.vue";
import StatusBadge from "./StatusBadge.vue";
import { Button } from "@/components/ui/button";
import { Card, CardContent, CardDescription, CardHeader, CardTitle } from "@/components/ui/card";
import { Table, TableBody, TableCell, TableHead, TableHeader, TableRow } from "@/components/ui/table";

const runs = ref<LoadRun[]>([]);
const selected = ref<string>();
const creating = ref(false);

async function load(): Promise<number> {
  runs.value = (await send(() => api.GET("/load-runs"))).slice().sort((a, b) => (b.startedAt ?? "").localeCompare(a.startedAt ?? ""));
  if (!selected.value && runs.value[0]) selected.value = runs.value[0].id;
  return runs.value.some((r) => ["queued", "warming-up", "running", "stopping"].includes(r.status)) ? 3000 : 10000;
}
const { refresh } = usePolling(load);

function started(run: LoadRun) {
  selected.value = run.id;
  refresh();
}
</script>

<template>
  <div class="grid gap-6">
    <Card>
      <CardHeader class="flex items-start justify-between gap-4">
        <div class="grid gap-1.5">
          <CardTitle>Load runs</CardTitle>
          <CardDescription>
            One load run at a time. The run records every request (anfragen.csv) and the phases of the migration (ereignisse.csv). Do not reset
            a database during a run.
          </CardDescription>
        </div>
        <Button class="shrink-0" @click="creating = true">New load run…</Button>
      </CardHeader>
      <CardContent>
        <p v-if="!runs.length" class="text-sm text-muted-foreground">No load run since the service started (the files of earlier runs stay on the volume).</p>
        <Table v-else>
          <TableHeader>
            <TableRow>
              <TableHead>Run</TableHead>
              <TableHead>Status</TableHead>
              <TableHead>Started</TableHead>
              <TableHead>Duration</TableHead>
              <TableHead class="text-right">Requests</TableHead>
              <TableHead class="text-right">Failed</TableHead>
              <TableHead>Description</TableHead>
            </TableRow>
          </TableHeader>
          <TableBody>
            <TableRow v-for="run in runs" :key="run.id" class="cursor-pointer" :class="run.id === selected && 'bg-muted'" @click="selected = run.id">
              <TableCell class="font-mono text-xs">{{ run.id.slice(0, 8) }}</TableCell>
              <TableCell><StatusBadge :status="run.status" /></TableCell>
              <TableCell>{{ formatTime(run.startedAt) }}</TableCell>
              <TableCell>{{ formatSpan(run.startedAt, run.finishedAt) }}</TableCell>
              <TableCell class="text-right tabular-nums">{{ formatNumber(run.summary?.requests) }}</TableCell>
              <TableCell class="text-right tabular-nums">{{ percent(run.summary?.failed, run.summary?.requests) }}</TableCell>
              <TableCell class="max-w-xs truncate text-muted-foreground">{{ run.request.description }}</TableCell>
            </TableRow>
          </TableBody>
        </Table>
      </CardContent>
    </Card>

    <LoadRunDetail v-if="selected" :key="selected" :run-id="selected" />
    <LoadRunDialog v-if="creating" @close="creating = false" @started="started" />
  </div>
</template>
