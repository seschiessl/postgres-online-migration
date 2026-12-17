<script setup lang="ts">
import { Toaster } from "@/components/ui/sonner";
import { Tabs, TabsContent, TabsList, TabsTrigger } from "@/components/ui/tabs";
import ConsistencyTab from "./components/ConsistencyTab.vue";
import DatabasesTab from "./components/DatabasesTab.vue";
import LoadRunsTab from "./components/LoadRunsTab.vue";
</script>

<template>
  <div class="min-h-screen bg-background text-foreground">
    <header class="border-b px-4 py-3">
      <h1 class="text-lg font-semibold">Administration</h1>
      <p class="text-sm text-muted-foreground">Test data, load runs and consistency checks of the mailbox application.</p>
    </header>
    <main class="mx-auto max-w-6xl p-4">
      <Tabs default-value="databases">
        <TabsList>
          <TabsTrigger value="databases">Databases</TabsTrigger>
          <TabsTrigger value="load">Load runs</TabsTrigger>
          <TabsTrigger value="consistency">Consistency</TabsTrigger>
        </TabsList>
        <TabsContent value="databases" force-mount class="mt-4 data-[state=inactive]:hidden"><DatabasesTab /></TabsContent>
        <TabsContent value="load" force-mount class="mt-4 data-[state=inactive]:hidden"><LoadRunsTab /></TabsContent>
        <TabsContent value="consistency" force-mount class="mt-4 data-[state=inactive]:hidden"><ConsistencyTab /></TabsContent>
      </Tabs>
    </main>
    <Toaster position="bottom-right" rich-colors />
  </div>
</template>
