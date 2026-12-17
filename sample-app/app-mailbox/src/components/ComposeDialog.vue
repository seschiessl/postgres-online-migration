<script setup lang="ts">
import { reactive } from "vue";
import { toast } from "vue-sonner";
import { Button } from "@/components/ui/button";
import { Dialog, DialogContent, DialogDescription, DialogFooter, DialogHeader, DialogTitle } from "@/components/ui/dialog";
import { Input } from "@/components/ui/input";
import { Label } from "@/components/ui/label";
import { Textarea } from "@/components/ui/textarea";
import { compose, state } from "../store";

const open = defineModel<boolean>("open", { required: true });
const draft = reactive({ to: "", subject: "", body: "" });

async function submit() {
  if (await compose(draft)) {
    toast.success("Saved to Sent");
    draft.to = draft.subject = draft.body = "";
    open.value = false;
  }
}
</script>

<template>
  <Dialog v-model:open="open">
    <DialogContent class="sm:max-w-xl">
      <form class="grid gap-4" @submit.prevent="submit">
        <DialogHeader>
          <DialogTitle>New message</DialogTitle>
          <DialogDescription>The message is stored in Sent. It is not delivered to anybody.</DialogDescription>
        </DialogHeader>
        <div class="grid gap-1.5">
          <Label for="to">To</Label>
          <Input id="to" v-model="draft.to" type="email" required />
        </div>
        <div class="grid gap-1.5">
          <Label for="subject">Subject</Label>
          <Input id="subject" v-model="draft.subject" maxlength="998" required />
        </div>
        <div class="grid gap-1.5">
          <Label for="text">Text</Label>
          <Textarea id="text" v-model="draft.body" rows="10" />
        </div>
        <DialogFooter>
          <Button type="button" variant="outline" @click="open = false">Cancel</Button>
          <Button type="submit" :disabled="state.saving">{{ state.saving ? "Saving…" : "Save to Sent" }}</Button>
        </DialogFooter>
      </form>
    </DialogContent>
  </Dialog>
</template>
