<script setup lang="ts">
import { computed, ref } from "vue";
import { toast } from "vue-sonner";
import { api, send } from "@/api/client";
import { Button } from "@/components/ui/button";
import { Dialog, DialogContent, DialogDescription, DialogFooter, DialogHeader, DialogTitle } from "@/components/ui/dialog";
import { Input } from "@/components/ui/input";
import { Label } from "@/components/ui/label";

const props = defineProps<{ alias: string }>();
const emit = defineEmits<{ close: []; done: [] }>();

const phrase = computed(() => `RESET ${props.alias}`);
const confirm = ref("");
const busy = ref(false);

async function submit() {
  busy.value = true;
  try {
    const result = await send(() => api.POST("/resets", { body: { database: props.alias, confirm: confirm.value } }));
    toast.success(`${props.alias} emptied (${result.tables.length} tables, ${result.durationMs} ms)`);
    emit("done");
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
    <DialogContent class="sm:max-w-md">
      <form class="grid gap-4" @submit.prevent="submit">
        <DialogHeader>
          <DialogTitle>Reset {{ alias }}</DialogTitle>
          <DialogDescription>
            Empties every table of the database (the schema stays) and sets the sequences back. This cannot be undone, and it must not
            happen during a load run.
          </DialogDescription>
        </DialogHeader>
        <div class="grid gap-1.5">
          <Label for="confirm">Type <code class="rounded bg-muted px-1">{{ phrase }}</code> to confirm</Label>
          <Input id="confirm" v-model="confirm" autocomplete="off" />
        </div>
        <DialogFooter>
          <Button type="button" variant="outline" @click="emit('close')">Cancel</Button>
          <Button type="submit" variant="destructive" :disabled="busy || confirm !== phrase">{{ busy ? "Resetting…" : "Reset" }}</Button>
        </DialogFooter>
      </form>
    </DialogContent>
  </Dialog>
</template>
