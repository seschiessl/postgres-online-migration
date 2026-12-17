<script setup lang="ts">
import { ArchiveIcon, FileIcon, FolderIcon, InboxIcon, SendIcon, Trash2Icon } from "@lucide/vue";
import type { Component } from "vue";
import { Button } from "@/components/ui/button";
import { ScrollArea } from "@/components/ui/scroll-area";
import { selectFolder, state } from "../store";

const icons: Record<string, Component> = {
  inbox: InboxIcon,
  sent: SendIcon,
  drafts: FileIcon,
  trash: Trash2Icon,
  archive: ArchiveIcon,
};
const icon = (name: string, system: boolean) => (system ? icons[name.toLowerCase()] : undefined) ?? FolderIcon;
</script>

<template>
  <nav aria-label="Folders" class="flex min-h-0 flex-1 flex-col gap-3">
    <ScrollArea class="min-h-0 flex-1">
      <ul class="grid gap-0.5">
        <li v-for="f in state.folders" :key="f.id">
          <Button
            variant="ghost"
            class="w-full justify-start gap-2"
            :class="[f.id === state.folderId && 'bg-muted font-semibold', f.parentId && 'pl-6']"
            @click="selectFolder(f.id)"
          >
            <component :is="icon(f.name, f.system)" />
            <span class="flex-1 truncate text-left">{{ f.name }}</span>
            <span class="text-xs tabular-nums text-muted-foreground">{{ f.messageCount }}</span>
          </Button>
        </li>
      </ul>
    </ScrollArea>
    <p v-if="state.mailbox" class="text-xs text-muted-foreground">
      {{ state.mailbox.address }}<br />
      {{ state.mailbox.messageCount }} messages, {{ state.mailbox.unreadCount }} unread
    </p>
  </nav>
</template>
