<script setup lang="ts">
import { reactive, ref } from "vue";
import { toast } from "vue-sonner";
import { api, fileUrl, send, type ConsistencyCheck } from "@/api/client";
import { usePolling } from "@/composables/usePolling";
import { formatNumber, formatSpan, formatTime } from "@/lib/format";
import StatusBadge from "./StatusBadge.vue";
import { Button } from "@/components/ui/button";
import { Card, CardContent, CardDescription, CardHeader, CardTitle } from "@/components/ui/card";
import { Input } from "@/components/ui/input";
import { Label } from "@/components/ui/label";
import { Select, SelectContent, SelectItem, SelectTrigger, SelectValue } from "@/components/ui/select";
import { Table, TableBody, TableCell, TableHead, TableHeader, TableRow } from "@/components/ui/table";

const checks = ref<ConsistencyCheck[]>([]);
const selected = ref<string>();
const busy = ref(false);
const form = reactive({ sourceDatabase: "source", targetDatabase: "target", chunkSize: 100000 });

const active = (c: ConsistencyCheck) => c.status === "queued" || c.status === "running";

async function load(): Promise<number> {
  checks.value = (await send(() => api.GET("/consistency-checks"))).slice().sort((a, b) => (b.startedAt ?? "").localeCompare(a.startedAt ?? ""));
  if (!selected.value && checks.value[0]) selected.value = checks.value[0].id;
  return checks.value.some(active) ? 2000 : 10000;
}
const { refresh } = usePolling(load);

async function start() {
  busy.value = true;
  try {
    const check = await send(() => api.POST("/consistency-checks", { body: { ...form } }));
    selected.value = check.id;
    toast.success("Consistency check started");
    refresh();
  } catch (e) {
    toast.error(e instanceof Error ? e.message : String(e));
  } finally {
    busy.value = false;
  }
}

const current = () => checks.value.find((c) => c.id === selected.value);
</script>

<template>
  <div class="grid gap-6">
    <Card>
      <CardHeader>
        <CardTitle>Consistency check</CardTitle>
        <CardDescription>
          Compares two databases table by table: rows, a checksum of the content (chunks of consecutive keys, only the chunks that differ are narrowed down
          to keys), missing and additional keys, violated foreign keys and whether the sequences of the target are behind. The check reads everything: for ten
          gigabytes expect minutes. This service has to be connected to both databases.
        </CardDescription>
      </CardHeader>
      <CardContent>
        <form class="flex flex-wrap items-end gap-3" @submit.prevent="start">
          <div class="grid gap-1">
            <Label class="text-xs">Source</Label>
            <Select v-model="form.sourceDatabase">
              <SelectTrigger class="w-36"><SelectValue /></SelectTrigger>
              <SelectContent><SelectItem value="source">source</SelectItem><SelectItem value="target">target</SelectItem></SelectContent>
            </Select>
          </div>
          <div class="grid gap-1">
            <Label class="text-xs">Target</Label>
            <Select v-model="form.targetDatabase">
              <SelectTrigger class="w-36"><SelectValue /></SelectTrigger>
              <SelectContent><SelectItem value="source">source</SelectItem><SelectItem value="target">target</SelectItem></SelectContent>
            </Select>
          </div>
          <div class="grid gap-1">
            <Label for="chunk" class="text-xs">Rows per chunk</Label>
            <Input id="chunk" v-model.number="form.chunkSize" type="number" min="1000" class="w-36" required />
          </div>
          <Button type="submit" :disabled="busy || form.sourceDatabase === form.targetDatabase">Start the check</Button>
        </form>
      </CardContent>
    </Card>

    <Card v-if="checks.length">
      <CardHeader><CardTitle>Checks</CardTitle></CardHeader>
      <CardContent class="grid gap-6">
        <Table>
          <TableHeader>
            <TableRow>
              <TableHead>Check</TableHead>
              <TableHead>Status</TableHead>
              <TableHead>Result</TableHead>
              <TableHead>Databases</TableHead>
              <TableHead>Started</TableHead>
              <TableHead>Duration</TableHead>
            </TableRow>
          </TableHeader>
          <TableBody>
            <TableRow v-for="c in checks" :key="c.id" class="cursor-pointer" :class="c.id === selected && 'bg-muted'" @click="selected = c.id">
              <TableCell class="font-mono text-xs">{{ c.id.slice(0, 8) }}</TableCell>
              <TableCell><StatusBadge :status="c.status" /></TableCell>
              <TableCell><StatusBadge v-if="c.result" :status="c.result" /></TableCell>
              <TableCell>{{ c.request.sourceDatabase }} → {{ c.request.targetDatabase }}</TableCell>
              <TableCell>{{ formatTime(c.startedAt) }}</TableCell>
              <TableCell>{{ formatSpan(c.startedAt, c.finishedAt) }}</TableCell>
            </TableRow>
          </TableBody>
        </Table>

        <div v-if="current()" class="grid gap-3">
          <div class="flex flex-wrap items-center gap-3">
            <span class="text-sm font-medium">Check {{ current()!.id.slice(0, 8) }}</span>
            <Button v-if="current()!.status === 'completed'" as="a" variant="outline" size="sm" :href="fileUrl(`/consistency-checks/${current()!.id}/konsistenz.csv`)" download>konsistenz.csv</Button>
            <span v-if="current()!.error" class="text-sm text-destructive">{{ current()!.error }}</span>
          </div>
          <Table v-if="current()!.tables?.length">
            <TableHeader>
              <TableRow>
                <TableHead>Table</TableHead>
                <TableHead class="text-right">Rows source</TableHead>
                <TableHead class="text-right">Rows target</TableHead>
                <TableHead class="text-right">Missing</TableHead>
                <TableHead class="text-right">Additional</TableHead>
                <TableHead class="text-right">FK violations</TableHead>
                <TableHead>Sequence</TableHead>
                <TableHead>Result</TableHead>
              </TableRow>
            </TableHeader>
            <TableBody>
              <TableRow v-for="t in current()!.tables" :key="t.table">
                <TableCell class="font-medium">{{ t.table }}</TableCell>
                <TableCell class="text-right tabular-nums">{{ formatNumber(t.rowsSource) }}</TableCell>
                <TableCell class="text-right tabular-nums">{{ formatNumber(t.rowsTarget) }}</TableCell>
                <TableCell class="text-right tabular-nums">{{ formatNumber(t.missingKeys) }}</TableCell>
                <TableCell class="text-right tabular-nums">{{ formatNumber(t.additionalKeys) }}</TableCell>
                <TableCell class="text-right tabular-nums">{{ formatNumber(t.fkViolations) }}</TableCell>
                <TableCell>{{ t.sequenceOk === undefined ? "–" : t.sequenceOk ? "ok" : "behind" }}</TableCell>
                <TableCell><StatusBadge :status="t.result" /></TableCell>
              </TableRow>
            </TableBody>
          </Table>
          <p v-else-if="active(current()!)" class="text-sm text-muted-foreground">Running…</p>
        </div>
      </CardContent>
    </Card>
  </div>
</template>
