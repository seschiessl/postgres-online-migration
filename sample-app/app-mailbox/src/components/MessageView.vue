<script setup lang="ts">
import { ArchiveIcon, MailIcon, PaperclipIcon, StarIcon, Trash2Icon, XIcon } from "@lucide/vue";
import { computed } from "vue";
import { Badge } from "@/components/ui/badge";
import { Button } from "@/components/ui/button";
import { ScrollArea } from "@/components/ui/scroll-area";
import { Separator } from "@/components/ui/separator";
import { remove, state, systemFolder, update } from "../store";

const message = computed(() => state.selected);
const trash = computed(() => systemFolder("Trash"));
const archive = computed(() => systemFolder("Archive"));
const folder = computed(() => state.folders.find((f) => f.id === message.value?.folderId));
const label = (id: number) => state.labels.find((l) => l.id === id);

const full = new Intl.DateTimeFormat(undefined, { dateStyle: "full", timeStyle: "medium" });
const size = (bytes: number) =>
  bytes < 1024 ? `${bytes} B` : bytes < 1048576 ? `${(bytes / 1024).toFixed(0)} KB` : `${(bytes / 1048576).toFixed(1)} MB`;
</script>

<template>
  <ScrollArea v-if="message" class="h-full">
    <article class="grid gap-3 p-4">
      <header class="grid gap-1.5">
        <h2 class="text-xl font-semibold">{{ message.subject || "(no subject)" }}</h2>
        <p class="text-sm text-muted-foreground">
          From <strong class="text-foreground">{{ message.from }}</strong> · {{ full.format(new Date(message.receivedAt)) }}
          <template v-if="folder"> · in {{ folder.name }}</template>
        </p>
        <p class="text-xs text-muted-foreground">
          To:
          <span v-for="(r, i) in message.recipients" :key="i">
            {{ i ? ", " : "" }}{{ r.displayName ? `${r.displayName} <${r.address}>` : r.address }}<template v-if="r.kind !== 'to'">
              ({{ r.kind }})</template
            >
          </span>
        </p>
        <div v-if="message.labelIds.length" class="flex flex-wrap gap-1">
          <Badge v-for="id in message.labelIds" :key="id" variant="outline" :style="{ borderColor: label(id)?.color }">
            {{ label(id)?.name ?? id }}
          </Badge>
        </div>
        <div class="flex flex-wrap gap-1.5 pt-1">
          <Button variant="outline" size="sm" :disabled="state.saving" @click="update(message, { starred: !message.starred })">
            <StarIcon :class="message.starred && 'fill-amber-400 text-amber-400'" />{{ message.starred ? "Unstar" : "Star" }}
          </Button>
          <Button variant="outline" size="sm" :disabled="state.saving" @click="update(message, { read: false })">
            <MailIcon />Mark unread
          </Button>
          <Button
            v-if="archive && message.folderId !== archive.id"
            variant="outline"
            size="sm"
            :disabled="state.saving"
            @click="update(message, { folderId: archive.id })"
          >
            <ArchiveIcon />Archive
          </Button>
          <Button
            v-if="trash && message.folderId !== trash.id"
            variant="outline"
            size="sm"
            :disabled="state.saving"
            @click="update(message, { folderId: trash.id })"
          >
            <Trash2Icon />To trash
          </Button>
          <Button variant="destructive" size="sm" :disabled="state.saving" @click="remove(message)"><XIcon />Delete</Button>
        </div>
      </header>
      <Separator />
      <pre class="font-[inherit] text-sm break-words whitespace-pre-wrap">{{ message.body }}</pre>
      <ul v-if="message.attachments.length" class="grid gap-1 text-sm">
        <li v-for="a in message.attachments" :key="a.id" class="flex items-center gap-1.5">
          <PaperclipIcon class="size-4 text-muted-foreground" />
          <a class="underline-offset-4 hover:underline" :href="`/api/v1/users/${state.user?.id}/messages/${message.id}/attachments/${a.id}`" download>
            {{ a.filename }}
          </a>
          <span class="text-xs text-muted-foreground">{{ a.contentType }}, {{ size(a.sizeBytes) }}</span>
        </li>
      </ul>
    </article>
  </ScrollArea>
  <p v-else class="p-4 text-sm text-muted-foreground">Select a message.</p>
</template>
