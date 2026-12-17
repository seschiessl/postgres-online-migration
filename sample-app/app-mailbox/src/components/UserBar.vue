<script setup lang="ts">
import { UserPlusIcon } from "@lucide/vue";
import { ref } from "vue";
import { Button } from "@/components/ui/button";
import { Dialog, DialogContent, DialogDescription, DialogFooter, DialogHeader, DialogTitle } from "@/components/ui/dialog";
import { Input } from "@/components/ui/input";
import { Label } from "@/components/ui/label";
import { Select, SelectContent, SelectItem, SelectTrigger, SelectValue } from "@/components/ui/select";
import { createUser, loadUsers, selectUser, state } from "../store";

const byId = ref("");
const creating = ref(false);
const username = ref("");
const displayName = ref("");

function choose(value: unknown) {
  const id = Number(value);
  if (id) void selectUser(id);
}

function openById() {
  const id = Number(byId.value);
  if (Number.isInteger(id) && id > 0) void selectUser(id);
}

async function create() {
  if (await createUser(username.value, displayName.value)) {
    creating.value = false;
    username.value = displayName.value = "";
  }
}
</script>

<template>
  <div class="flex flex-wrap items-center gap-2">
    <Select :model-value="state.user ? String(state.user.id) : undefined" @update:model-value="choose">
      <SelectTrigger class="w-64" aria-label="User"><SelectValue placeholder="Choose a user…" /></SelectTrigger>
      <SelectContent>
        <SelectItem v-for="u in state.users" :key="u.id" :value="String(u.id)">{{ u.displayName }} ({{ u.username }})</SelectItem>
      </SelectContent>
    </Select>
    <Button v-if="state.usersCursor" variant="ghost" size="sm" @click="loadUsers(true)">more users</Button>

    <form class="flex items-center gap-1.5" @submit.prevent="openById">
      <Input v-model="byId" inputmode="numeric" placeholder="user id" aria-label="Open a user by id" class="w-24" />
      <Button type="submit" variant="outline">Open</Button>
    </form>

    <Button variant="outline" @click="creating = true"><UserPlusIcon />New user</Button>

    <Dialog v-model:open="creating">
      <DialogContent class="sm:max-w-md">
        <form class="grid gap-4" @submit.prevent="create">
          <DialogHeader>
            <DialogTitle>New user</DialogTitle>
            <DialogDescription>The mailbox and its system folders are created with the user.</DialogDescription>
          </DialogHeader>
          <div class="grid gap-1.5">
            <Label for="username">Username</Label>
            <Input id="username" v-model="username" pattern="[a-zA-Z0-9][a-zA-Z0-9._\-]{1,62}" required placeholder="anna.schmidt" />
          </div>
          <div class="grid gap-1.5">
            <Label for="displayName">Name</Label>
            <Input id="displayName" v-model="displayName" maxlength="120" required placeholder="Anna Schmidt" />
          </div>
          <DialogFooter>
            <Button type="button" variant="outline" @click="creating = false">Cancel</Button>
            <Button type="submit" :disabled="state.saving">{{ state.saving ? "Saving…" : "Create" }}</Button>
          </DialogFooter>
        </form>
      </DialogContent>
    </Dialog>
  </div>
</template>
