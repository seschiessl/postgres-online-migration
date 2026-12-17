<script setup lang="ts">
import type { DatabaseStats } from "@/api/client";
import { formatBytes, formatNumber } from "@/lib/format";
import { Badge } from "@/components/ui/badge";
import { Button } from "@/components/ui/button";
import { Card, CardContent, CardDescription, CardFooter, CardHeader, CardTitle } from "@/components/ui/card";
import { Table, TableBody, TableCell, TableHead, TableHeader, TableRow } from "@/components/ui/table";

defineProps<{ alias: string; stats?: DatabaseStats; error?: string }>();
defineEmits<{ seed: []; reset: [] }>();
</script>

<template>
  <Card>
    <CardHeader>
      <CardTitle class="flex items-center gap-2">
        {{ alias }}
        <Badge v-if="stats" variant="outline" class="tabular-nums">{{ formatBytes(stats.sizeBytes) }}</Badge>
      </CardTitle>
      <CardDescription v-if="!stats">
        {{ error ? "Not available here: " + error : "Loading…" }}
      </CardDescription>
      <CardDescription v-else>
        {{ formatNumber(stats.tables.reduce((n, t) => n + t.rows, 0)) }} rows in {{ stats.tables.length }} tables
        <template v-if="!stats.tables.every((t) => t.exact)">(estimated)</template>
      </CardDescription>
    </CardHeader>
    <CardContent v-if="stats" class="grid gap-4">
      <Table>
        <TableHeader>
          <TableRow>
            <TableHead>Table</TableHead>
            <TableHead class="text-right">Rows</TableHead>
            <TableHead class="text-right">Size</TableHead>
          </TableRow>
        </TableHeader>
        <TableBody>
          <TableRow v-for="t in stats.tables" :key="t.name">
            <TableCell>{{ t.name }}</TableCell>
            <TableCell class="text-right tabular-nums">{{ formatNumber(t.rows) }}</TableCell>
            <TableCell class="text-right tabular-nums">{{ formatBytes(t.totalBytes) }}</TableCell>
          </TableRow>
        </TableBody>
      </Table>
      <p class="text-xs text-muted-foreground">
        Sequences:
        <span v-for="(s, i) in stats.sequences" :key="s.name">{{ i ? ", " : "" }}{{ s.name }} = {{ s.lastValue ?? "unused" }}</span>
      </p>
    </CardContent>
    <CardFooter v-if="stats" class="gap-2">
      <Button size="sm" @click="$emit('seed')">Seed…</Button>
      <Button size="sm" variant="destructive" @click="$emit('reset')">Reset…</Button>
    </CardFooter>
  </Card>
</template>
