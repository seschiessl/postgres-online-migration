<script setup lang="ts">
import { reactive, ref } from "vue";
import { toast } from "vue-sonner";
import { api, send, type SeedRequest } from "@/api/client";
import { Button } from "@/components/ui/button";
import { Dialog, DialogContent, DialogDescription, DialogFooter, DialogHeader, DialogTitle } from "@/components/ui/dialog";
import { Input } from "@/components/ui/input";
import { Label } from "@/components/ui/label";

const props = defineProps<{ alias: string }>();
const emit = defineEmits<{ close: []; started: [] }>();

// The defaults are the example of the README of the service: 20,000 users with about a million messages.
const form = reactive({
  seed: 1,
  users: 20000,
  meanMessagesPerUser: 50,
  skew: 0.8,
  bodyMin: 500,
  bodyMax: 8000,
  attachmentShare: 0.05,
  attachmentMin: 2000,
  attachmentMax: 200000,
  replyShare: 0.3,
  recipientsPerMessage: 2.5,
  labelsPerUser: 5,
  stopAtSizeGiB: undefined as number | undefined,
});
const busy = ref(false);

function request(): SeedRequest {
  return {
    database: props.alias,
    seed: form.seed,
    profile: {
      users: form.users,
      meanMessagesPerUser: form.meanMessagesPerUser,
      skew: form.skew,
      bodyBytes: { min: form.bodyMin, max: form.bodyMax },
      attachmentShare: form.attachmentShare,
      attachmentBytes: { min: form.attachmentMin, max: form.attachmentMax },
      replyShare: form.replyShare,
      recipientsPerMessage: form.recipientsPerMessage,
      labelsPerUser: form.labelsPerUser,
    },
    ...(form.stopAtSizeGiB ? { stopAtSizeBytes: Math.round(form.stopAtSizeGiB * 1024 ** 3) } : {}),
  };
}

async function submit() {
  busy.value = true;
  try {
    await send(() => api.POST("/seed-runs", { body: request() }));
    toast.success(`Seeding ${props.alias} started`);
    emit("started");
    emit("close");
  } catch (e) {
    toast.error(e instanceof Error ? e.message : String(e));
  } finally {
    busy.value = false;
  }
}

const fields: { key: keyof typeof form; label: string; step?: string; hint?: string }[] = [
  { key: "users", label: "Users" },
  { key: "meanMessagesPerUser", label: "Messages per user (mean)" },
  { key: "skew", label: "Skew (Zipf)", step: "0.05", hint: "0 = all users alike, higher = a few huge mailboxes" },
  { key: "bodyMin", label: "Text, min bytes" },
  { key: "bodyMax", label: "Text, max bytes" },
  { key: "attachmentShare", label: "Share with attachment", step: "0.01" },
  { key: "attachmentMin", label: "Attachment, min bytes" },
  { key: "attachmentMax", label: "Attachment, max bytes" },
  { key: "replyShare", label: "Share of replies", step: "0.05" },
  { key: "recipientsPerMessage", label: "Recipients (mean)", step: "0.1" },
  { key: "labelsPerUser", label: "Labels per user" },
  { key: "seed", label: "Seed" },
  { key: "stopAtSizeGiB", label: "Stop at size (GiB)", step: "0.1", hint: "optional, stops scheduling when the database is this big" },
];
</script>

<template>
  <Dialog :open="true" @update:open="(open) => !open && emit('close')">
    <DialogContent class="sm:max-w-2xl">
      <form class="grid gap-4" @submit.prevent="submit">
        <DialogHeader>
          <DialogTitle>Seed {{ alias }}</DialogTitle>
          <DialogDescription>
            The database has to be empty (reset it first). Row-heavy or byte-heavy is a choice of the profile: with the defaults most bytes
            are attachments, lower their share and size for many small rows.
          </DialogDescription>
        </DialogHeader>
        <div class="grid grid-cols-2 gap-x-4 gap-y-3 sm:grid-cols-3">
          <div v-for="f in fields" :key="f.key" class="grid gap-1">
            <Label :for="f.key" class="text-xs">{{ f.label }}</Label>
            <Input :id="f.key" v-model.number="form[f.key]" type="number" :step="f.step ?? '1'" min="0" :required="f.key !== 'stopAtSizeGiB'" />
            <span v-if="f.hint" class="text-[11px] text-muted-foreground">{{ f.hint }}</span>
          </div>
        </div>
        <DialogFooter>
          <Button type="button" variant="outline" @click="emit('close')">Cancel</Button>
          <Button type="submit" :disabled="busy">{{ busy ? "Starting…" : "Start seeding" }}</Button>
        </DialogFooter>
      </form>
    </DialogContent>
  </Dialog>
</template>
