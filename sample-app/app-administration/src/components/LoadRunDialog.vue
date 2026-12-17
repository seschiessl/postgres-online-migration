<script setup lang="ts">
import { computed, reactive, ref } from "vue";
import { toast } from "vue-sonner";
import { api, send, type LoadRun, type LoadRunRequest } from "@/api/client";
import { Button } from "@/components/ui/button";
import { Dialog, DialogContent, DialogDescription, DialogFooter, DialogHeader, DialogTitle } from "@/components/ui/dialog";
import { Input } from "@/components/ui/input";
import { Label } from "@/components/ui/label";
import { Select, SelectContent, SelectItem, SelectTrigger, SelectValue } from "@/components/ui/select";

const emit = defineEmits<{ close: []; started: [run: LoadRun] }>();

const OPERATIONS = ["listMessages", "getMessage", "searchMessages", "listFolders", "createMessage", "updateMessage", "deleteMessage"] as const;

// The scenario of the README of the service, shortened to ten minutes.
const form = reactive({
  baseUrl: "http://service-mailbox.service-mailbox.svc/api/v1",
  description: "",
  arrivalRatePerSecond: 50,
  duration: "PT10M",
  warmup: "PT30S",
  requestTimeoutMs: 5000,
  maxInFlight: 500,
  seed: 1,
  distribution: "zipf" as "zipf" | "uniform",
  zipfExponent: 0.8,
  sampleSize: 1000,
  mix: { listMessages: 40, getMessage: 25, searchMessages: 5, listFolders: 5, createMessage: 15, updateMessage: 8, deleteMessage: 2 } as Record<string, number>,
});
const busy = ref(false);

const total = computed(() => Object.values(form.mix).reduce((a, b) => a + (b || 0), 0));
const writeShare = computed(() =>
  total.value ? (((form.mix.createMessage ?? 0) + (form.mix.updateMessage ?? 0) + (form.mix.deleteMessage ?? 0)) / total.value) * 100 : 0,
);

function request(): LoadRunRequest {
  return {
    baseUrl: form.baseUrl,
    ...(form.description ? { description: form.description } : {}),
    scenario: {
      arrivalRatePerSecond: form.arrivalRatePerSecond,
      duration: form.duration,
      warmup: form.warmup,
      requestTimeoutMs: form.requestTimeoutMs,
      maxInFlight: form.maxInFlight,
      seed: form.seed,
      mix: Object.fromEntries(Object.entries(form.mix).filter(([, weight]) => weight > 0)),
      users: { distribution: form.distribution, zipfExponent: form.zipfExponent, sampleSize: form.sampleSize },
    },
  };
}

async function submit() {
  busy.value = true;
  try {
    const run = await send(() => api.POST("/load-runs", { body: request() }));
    toast.success("Load run started");
    emit("started", run);
    emit("close");
  } catch (e) {
    toast.error(e instanceof Error ? e.message : String(e));
  } finally {
    busy.value = false;
  }
}
</script>

<template>
  <Dialog :open="true" @update:open="(open) => !open && emit('close')">
    <DialogContent class="max-h-[90vh] overflow-y-auto sm:max-w-3xl">
      <form class="grid gap-4" @submit.prevent="submit">
        <DialogHeader>
          <DialogTitle>New load run</DialogTitle>
          <DialogDescription>
            An open-loop load against the mailbox service: requests start at the arrival rate whether the earlier ones are answered or not, and
            the latency is measured from the planned start, so a stall during the switch-over shows.
          </DialogDescription>
        </DialogHeader>

        <div class="grid gap-3 sm:grid-cols-2">
          <div class="grid gap-1 sm:col-span-2">
            <Label for="baseUrl" class="text-xs">Address of the mailbox service (with /api/v1; an address that moves with the switch-over)</Label>
            <Input id="baseUrl" v-model="form.baseUrl" type="url" required />
          </div>
          <div class="grid gap-1 sm:col-span-2">
            <Label for="description" class="text-xs">Description (free text, for the metadata of the run)</Label>
            <Input id="description" v-model="form.description" placeholder="e.g. I1, 10 GB, write freeze 5 s" />
          </div>
          <div class="grid gap-1">
            <Label for="rate" class="text-xs">Requests per second</Label>
            <Input id="rate" v-model.number="form.arrivalRatePerSecond" type="number" min="1" required />
          </div>
          <div class="grid gap-1">
            <Label for="duration" class="text-xs">Duration (ISO 8601, without the warm-up)</Label>
            <Input id="duration" v-model="form.duration" placeholder="PT30M" required />
          </div>
          <div class="grid gap-1">
            <Label for="warmup" class="text-xs">Warm-up (not recorded)</Label>
            <Input id="warmup" v-model="form.warmup" placeholder="PT30S" required />
          </div>
          <div class="grid gap-1">
            <Label for="timeout" class="text-xs">Timeout of a request (ms)</Label>
            <Input id="timeout" v-model.number="form.requestTimeoutMs" type="number" min="100" required />
          </div>
          <div class="grid gap-1">
            <Label for="inflight" class="text-xs">Max requests under way</Label>
            <Input id="inflight" v-model.number="form.maxInFlight" type="number" min="1" required />
          </div>
          <div class="grid gap-1">
            <Label for="seed" class="text-xs">Seed</Label>
            <Input id="seed" v-model.number="form.seed" type="number" required />
          </div>
        </div>

        <div class="grid gap-2">
          <Label class="text-sm font-medium">Mix of the operations (weights) — {{ writeShare.toFixed(0) }} % writes</Label>
          <div class="grid grid-cols-2 gap-3 sm:grid-cols-4">
            <div v-for="op in OPERATIONS" :key="op" class="grid gap-1">
              <Label :for="op" class="text-xs">{{ op }}</Label>
              <Input :id="op" v-model.number="form.mix[op]" type="number" min="0" />
            </div>
          </div>
        </div>

        <div class="grid gap-2">
          <Label class="text-sm font-medium">Which users</Label>
          <div class="grid gap-3 sm:grid-cols-3">
            <div class="grid gap-1">
              <Label class="text-xs">Distribution</Label>
              <Select v-model="form.distribution">
                <SelectTrigger><SelectValue /></SelectTrigger>
                <SelectContent>
                  <SelectItem value="zipf">zipf (some users much more active)</SelectItem>
                  <SelectItem value="uniform">uniform</SelectItem>
                </SelectContent>
              </Select>
            </div>
            <div class="grid gap-1">
              <Label for="exponent" class="text-xs">Zipf exponent</Label>
              <Input id="exponent" v-model.number="form.zipfExponent" type="number" step="0.05" min="0" :disabled="form.distribution === 'uniform'" />
            </div>
            <div class="grid gap-1">
              <Label for="sample" class="text-xs">Sample (the lowest user ids)</Label>
              <Input id="sample" v-model.number="form.sampleSize" type="number" min="1" required />
            </div>
          </div>
        </div>

        <DialogFooter>
          <Button type="button" variant="outline" @click="emit('close')">Cancel</Button>
          <Button type="submit" :disabled="busy || total === 0">{{ busy ? "Starting…" : "Start the run" }}</Button>
        </DialogFooter>
      </form>
    </DialogContent>
  </Dialog>
</template>
