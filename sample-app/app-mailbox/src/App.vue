<script setup lang="ts">
import { PauseIcon, SquarePenIcon } from "@lucide/vue";
import { onBeforeUnmount, onMounted, ref, watch } from "vue";
import { toast } from "vue-sonner";
import { connection, refreshStatus } from "./api/client";
import { Alert, AlertDescription, AlertTitle } from "@/components/ui/alert";
import { Button } from "@/components/ui/button";
import { Toaster } from "@/components/ui/sonner";
import { TooltipProvider } from "@/components/ui/tooltip";
import { loadUsers, state } from "./store";
import ComposeDialog from "./components/ComposeDialog.vue";
import FolderList from "./components/FolderList.vue";
import MessageList from "./components/MessageList.vue";
import MessageView from "./components/MessageView.vue";
import StatusBar from "./components/StatusBar.vue";
import UserBar from "./components/UserBar.vue";

const composing = ref(false);
let timer: ReturnType<typeof setInterval> | undefined;

onMounted(() => {
  void refreshStatus();
  void loadUsers();
  // The status says whether the writes are frozen, also while nobody writes.
  timer = setInterval(refreshStatus, 3000);
});
onBeforeUnmount(() => clearInterval(timer));

watch(
  () => state.error,
  (error) => {
    if (error) toast.error(error);
  },
);
</script>

<template>
  <TooltipProvider>
    <div class="flex h-screen flex-col bg-background text-foreground max-lg:h-auto max-lg:min-h-screen">
      <header class="flex flex-wrap items-center gap-x-5 gap-y-2 border-b px-4 py-2">
        <h1 class="text-lg font-semibold">Mailbox</h1>
        <UserBar />
        <StatusBar class="ml-auto max-lg:ml-0" />
      </header>

      <Alert v-if="connection.frozen" class="rounded-none border-x-0 border-t-0 border-amber-500/50 text-amber-700 dark:text-amber-400">
        <PauseIcon />
        <AlertTitle>The writes are paused for a switch-over of the database</AlertTitle>
        <AlertDescription class="text-amber-700/90 dark:text-amber-400/90">
          Reading works. A change you make waits and is saved as soon as the writes are open again.
        </AlertDescription>
      </Alert>

      <main v-if="state.user" class="grid min-h-0 flex-1 grid-cols-[13rem_minmax(18rem,26rem)_1fr] max-lg:block">
        <aside class="flex min-h-0 flex-col gap-3 border-r p-3">
          <Button :disabled="state.saving" @click="composing = true"><SquarePenIcon />Write</Button>
          <FolderList />
        </aside>
        <section class="min-h-0 border-r"><MessageList /></section>
        <section class="min-h-0 bg-card"><MessageView /></section>
      </main>
      <main v-else class="px-4 py-10 text-muted-foreground">
        <p>Choose a user, or open one by its id, to see the mailbox.</p>
      </main>

      <ComposeDialog v-model:open="composing" />
      <Toaster position="bottom-right" rich-colors />
    </div>
  </TooltipProvider>
</template>
