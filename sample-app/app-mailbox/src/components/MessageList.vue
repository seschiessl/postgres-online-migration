<script setup lang="ts">
import { PaperclipIcon, SearchIcon, StarIcon } from "@lucide/vue";
import { ref } from "vue";
import { Button } from "@/components/ui/button";
import { Checkbox } from "@/components/ui/checkbox";
import { Input } from "@/components/ui/input";
import { Label } from "@/components/ui/label";
import { ScrollArea } from "@/components/ui/scroll-area";
import { Skeleton } from "@/components/ui/skeleton";
import { loadMessages, open, search, state, toggleUnreadOnly } from "../store";

const query = ref("");

const time = new Intl.DateTimeFormat(undefined, { dateStyle: "medium", timeStyle: "short" });
</script>

<template>
  <div class="flex h-full min-h-0 flex-col">
    <div class="grid gap-2 border-b p-3">
      <form class="flex gap-1.5" role="search" @submit.prevent="search(query)">
        <Input v-model="query" type="search" placeholder="Search (3 characters or more)" aria-label="Search" />
        <Button type="submit" variant="outline" size="icon" aria-label="Search"><SearchIcon /></Button>
      </form>
      <div class="flex items-center gap-2">
        <Checkbox id="unread" :model-value="state.unreadOnly" @update:model-value="toggleUnreadOnly" />
        <Label for="unread" class="text-muted-foreground">unread only</Label>
      </div>
      <p v-if="state.query" class="text-xs text-muted-foreground">Results for “{{ state.query }}”</p>
    </div>

    <ScrollArea class="min-h-0 flex-1">
      <ul v-if="state.messages.length" class="divide-y">
        <li v-for="m in state.messages" :key="m.id">
          <button
            type="button"
            class="flex w-full flex-col gap-0.5 px-3 py-2 text-left outline-none hover:bg-muted/60 focus-visible:bg-muted"
            :class="[!m.read && 'bg-primary/5', m.id === state.selected?.id && 'bg-muted']"
            @click="open(m.id)"
          >
            <span class="flex items-baseline justify-between gap-2">
              <span class="truncate text-sm" :class="!m.read && 'font-semibold'">{{ m.from }}</span>
              <span class="shrink-0 text-xs text-muted-foreground">{{ time.format(new Date(m.receivedAt)) }}</span>
            </span>
            <span class="flex items-center gap-1 truncate text-sm" :class="!m.read && 'font-semibold'">
              <StarIcon v-if="m.starred" class="size-3.5 shrink-0 fill-amber-400 text-amber-400" aria-label="starred" />
              <PaperclipIcon v-if="m.hasAttachments" class="size-3.5 shrink-0 text-muted-foreground" aria-label="attachments" />
              <span class="truncate">{{ m.subject || "(no subject)" }}</span>
            </span>
            <span class="truncate text-xs text-muted-foreground">{{ m.snippet }}</span>
          </button>
        </li>
      </ul>
      <div v-else-if="state.loading" class="grid gap-3 p-3">
        <Skeleton v-for="i in 6" :key="i" class="h-14 w-full" />
      </div>
      <p v-else class="p-3 text-sm text-muted-foreground">No messages.</p>
      <div v-if="state.cursor" class="p-3">
        <Button variant="outline" class="w-full" :disabled="state.loading" @click="loadMessages(true)">Load more</Button>
      </div>
    </ScrollArea>
  </div>
</template>
