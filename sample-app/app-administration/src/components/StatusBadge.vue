<script setup lang="ts">
import { computed } from "vue";
import { Badge } from "@/components/ui/badge";

const props = defineProps<{ status: string }>();

// green: finished well, amber: under way, red: failed or deviating, grey: the rest
const classes = computed(() => {
  switch (props.status) {
    case "completed":
    case "ok":
      return "border-emerald-500/60 text-emerald-700 dark:text-emerald-400";
    case "running":
    case "warming-up":
    case "queued":
    case "stopping":
      return "border-amber-500 bg-amber-500/10 text-amber-700 dark:text-amber-400";
    case "failed":
    case "deviation":
      return "border-destructive text-destructive";
    default:
      return "text-muted-foreground";
  }
});
</script>

<template>
  <Badge variant="outline" :class="classes">{{ status }}</Badge>
</template>
