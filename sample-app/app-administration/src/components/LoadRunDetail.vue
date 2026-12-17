<script setup lang="ts">
import { ref } from "vue";
import { toast } from "vue-sonner";
import { api, EVENT_NAMES, fileUrl, send, type LoadRun, type RunEvent, type RunEventName, type Verification } from "@/api/client";
import { usePolling } from "@/composables/usePolling";
import { formatLatency, formatNumber, formatSpan, formatTime, percent } from "@/lib/format";
import StatusBadge from "./StatusBadge.vue";
import { Button } from "@/components/ui/button";
import { Card, CardContent, CardDescription, CardHeader, CardTitle } from "@/components/ui/card";
import { Input } from "@/components/ui/input";
import { Select, SelectContent, SelectItem, SelectTrigger, SelectValue } from "@/components/ui/select";
import { Table, TableBody, TableCell, TableHead, TableHeader, TableRow } from "@/components/ui/table";

const props = defineProps<{ runId: string }>();

const run = ref<LoadRun>();
const events = ref<RunEvent[]>([]);
const details = ref("");
const verifyAlias = ref("");
const verification = ref<Verification>();
const busy = ref(false);

const active = (r?: LoadRun) => !!r && ["queued", "warming-up", "running", "stopping"].includes(r.status);

async function load(): Promise<number> {
  const params = { params: { path: { runId: props.runId } } };
  [run.value, events.value] = await Promise.all([send(() => api.GET("/load-runs/{runId}", params)), send(() => api.GET("/load-runs/{runId}/events", params))]);
  // The default database to verify: the one that answered the writes last, as far as the run saw it (quelle/ziel are the values
  // of X-Database in German, source and target).
  if (!verifyAlias.value) verifyAlias.value = run.value.summary?.requestsByDatabase?.["ziel"] ? "target" : "source";
  return active(run.value) ? 2000 : 15000;
}
const { refresh } = usePolling(load);

async function act<T>(call: () => Promise<T>, done?: (value: T) => void) {
  busy.value = true;
  try {
    done?.(await call());
    refresh();
  } catch (e) {
    toast.error(e instanceof Error ? e.message : String(e));
  } finally {
    busy.value = false;
  }
}

const stop = () => act(() => send(() => api.DELETE("/load-runs/{runId}", { params: { path: { runId: props.runId } } })), () => toast.success("The run is stopping"));
const post = (event: RunEventName) =>
  act(
    () => send(() => api.POST("/load-runs/{runId}/events", { params: { path: { runId: props.runId } }, body: { event, ...(details.value ? { details: details.value } : {}) } })),
    () => (details.value = ""),
  );
const verify = () =>
  act(
    () => send(() => api.POST("/load-runs/{runId}/verifications", { params: { path: { runId: props.runId } }, body: { database: verifyAlias.value } })),
    (v) => (verification.value = v),
  );

const parts = (r: LoadRun) => [
  { name: "Reads", part: r.summary?.reads },
  { name: "Writes", part: r.summary?.writes },
];
</script>

<template>
  <Card v-if="run">
    <CardHeader>
      <CardTitle class="flex flex-wrap items-center gap-3">
        Run {{ run.id.slice(0, 8) }}
        <StatusBadge :status="run.status" />
        <Button v-if="active(run)" variant="destructive" size="sm" :disabled="busy" @click="stop">Stop</Button>
      </CardTitle>
      <CardDescription>
        {{ run.request.baseUrl }} · {{ run.request.scenario.arrivalRatePerSecond }} requests/s for {{ run.request.scenario.duration }} ·
        started {{ formatTime(run.startedAt) }} · {{ formatSpan(run.startedAt, run.finishedAt) }}
        <template v-if="run.request.description"> · {{ run.request.description }}</template>
        <span v-if="run.error" class="block text-destructive">{{ run.error }}</span>
      </CardDescription>
    </CardHeader>
    <CardContent class="grid gap-6">
      <div v-if="run.summary" class="grid gap-4">
        <div class="grid grid-cols-3 gap-3 text-sm">
          <div><div class="text-xs text-muted-foreground">Requests</div><div class="text-lg font-semibold tabular-nums">{{ formatNumber(run.summary.requests) }}</div></div>
          <div><div class="text-xs text-muted-foreground">Failed</div><div class="text-lg font-semibold tabular-nums">{{ formatNumber(run.summary.failed) }}</div></div>
          <div><div class="text-xs text-muted-foreground">Failure rate</div><div class="text-lg font-semibold tabular-nums">{{ percent(run.summary.failed, run.summary.requests) }}</div></div>
        </div>
        <Table>
          <TableHeader>
            <TableRow>
              <TableHead />
              <TableHead class="text-right">Requests</TableHead>
              <TableHead class="text-right">Failed</TableHead>
              <TableHead class="text-right">p50</TableHead>
              <TableHead class="text-right">p95</TableHead>
              <TableHead class="text-right">p99</TableHead>
              <TableHead class="text-right">max</TableHead>
            </TableRow>
          </TableHeader>
          <TableBody>
            <TableRow v-for="p in parts(run)" :key="p.name">
              <TableCell class="font-medium">{{ p.name }}</TableCell>
              <TableCell class="text-right tabular-nums">{{ formatNumber(p.part?.requests) }}</TableCell>
              <TableCell class="text-right tabular-nums">{{ formatNumber(p.part?.failed) }}</TableCell>
              <TableCell class="text-right tabular-nums">{{ formatLatency(p.part?.latencyMs?.p50) }}</TableCell>
              <TableCell class="text-right tabular-nums">{{ formatLatency(p.part?.latencyMs?.p95) }}</TableCell>
              <TableCell class="text-right tabular-nums">{{ formatLatency(p.part?.latencyMs?.p99) }}</TableCell>
              <TableCell class="text-right tabular-nums">{{ formatLatency(p.part?.latencyMs?.max) }}</TableCell>
            </TableRow>
          </TableBody>
        </Table>
        <div class="grid gap-4 sm:grid-cols-2">
          <div>
            <div class="mb-1 text-xs text-muted-foreground">Errors by code (503 is the write freeze)</div>
            <p v-if="!Object.keys(run.summary.errorsByCode ?? {}).length" class="text-sm">none</p>
            <div v-for="(n, code) in run.summary.errorsByCode" :key="code" class="flex justify-between text-sm tabular-nums"><span>{{ code }}</span><span>{{ formatNumber(n) }}</span></div>
          </div>
          <div>
            <div class="mb-1 text-xs text-muted-foreground">Requests per database (X-Database: quelle = source, ziel = target)</div>
            <div v-for="(n, db) in run.summary.requestsByDatabase" :key="db" class="flex justify-between text-sm tabular-nums"><span>{{ db }}</span><span>{{ formatNumber(n) }}</span></div>
          </div>
        </div>
      </div>
      <p v-else class="text-sm text-muted-foreground">No requests recorded yet.</p>

      <div class="grid gap-2">
        <div class="text-sm font-medium">Events of the migration (ereignisse.csv)</div>
        <p class="text-xs text-muted-foreground">
          The migration procedure posts the phases as they happen; they can be set by hand here too. The time is the moment of the call.
        </p>
        <div class="flex flex-wrap gap-1.5">
          <Button v-for="name in EVENT_NAMES" :key="name" variant="outline" size="sm" :disabled="busy || !active(run)" @click="post(name)">{{ name }}</Button>
        </div>
        <Input v-model="details" placeholder="details (optional)" class="max-w-md" />
        <Table v-if="events.length">
          <TableBody>
            <TableRow v-for="(e, i) in events" :key="i">
              <TableCell class="tabular-nums">{{ formatTime(e.time) }}</TableCell>
              <TableCell class="font-medium">{{ e.event }}</TableCell>
              <TableCell class="text-muted-foreground">{{ e.details }}</TableCell>
            </TableRow>
          </TableBody>
        </Table>
      </div>

      <div class="grid gap-2">
        <div class="text-sm font-medium">Files</div>
        <div class="flex flex-wrap gap-2 text-sm">
          <Button as="a" variant="outline" size="sm" :href="fileUrl(`/load-runs/${run.id}/requests.csv`)" download>anfragen.csv (every request)</Button>
          <Button as="a" variant="outline" size="sm" :href="fileUrl(`/load-runs/${run.id}/events.csv`)" download>ereignisse.csv (the phases)</Button>
        </div>
      </div>

      <div class="grid gap-2">
        <div class="text-sm font-medium">Verification (K3)</div>
        <p class="text-xs text-muted-foreground">Looks for every acknowledged write of this run in a database: exactly once, with the same content.</p>
        <div class="flex flex-wrap items-center gap-2">
          <Select v-model="verifyAlias">
            <SelectTrigger class="w-40"><SelectValue /></SelectTrigger>
            <SelectContent><SelectItem value="source">source</SelectItem><SelectItem value="target">target</SelectItem></SelectContent>
          </Select>
          <Button size="sm" :disabled="busy || active(run)" @click="verify">Verify</Button>
          <span v-if="active(run)" class="text-xs text-muted-foreground">after the run</span>
        </div>
        <div v-if="verification" class="grid grid-cols-3 gap-3 text-sm sm:grid-cols-6">
          <div><div class="text-xs text-muted-foreground">Acknowledged</div><div class="font-semibold tabular-nums">{{ formatNumber(verification.acknowledgedWrites) }}</div></div>
          <div><div class="text-xs text-muted-foreground">Found</div><div class="font-semibold tabular-nums">{{ formatNumber(verification.found) }}</div></div>
          <div><div class="text-xs text-muted-foreground">Missing</div><div class="font-semibold tabular-nums" :class="verification.missing > 0 && 'text-destructive'">{{ formatNumber(verification.missing) }}</div></div>
          <div><div class="text-xs text-muted-foreground">Duplicated</div><div class="font-semibold tabular-nums" :class="verification.duplicated > 0 && 'text-destructive'">{{ formatNumber(verification.duplicated) }}</div></div>
          <div><div class="text-xs text-muted-foreground">Different</div><div class="font-semibold tabular-nums" :class="verification.different > 0 && 'text-destructive'">{{ formatNumber(verification.different) }}</div></div>
          <div><div class="text-xs text-muted-foreground">Unknown</div><div class="font-semibold tabular-nums">{{ formatNumber(verification.unknown) }}</div></div>
        </div>
        <div v-if="verification?.examples?.length" class="text-xs text-muted-foreground">
          Examples: <span v-for="(x, i) in verification.examples" :key="i">{{ i ? "; " : "" }}{{ x.problem }} {{ x.clientRef ?? x.id }}</span>
        </div>
      </div>
    </CardContent>
  </Card>
  <p v-else class="text-sm text-muted-foreground">Loading…</p>
</template>
