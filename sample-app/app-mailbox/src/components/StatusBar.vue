<script setup lang="ts">
import { Loader2Icon } from "@lucide/vue";
import { connection } from "../api/client";
import { Badge } from "@/components/ui/badge";
import { Tooltip, TooltipContent, TooltipTrigger } from "@/components/ui/tooltip";
import { state } from "../store";
</script>

<template>
  <div class="flex items-center gap-2" aria-live="polite">
    <Loader2Icon v-if="state.saving || state.loading" class="size-4 animate-spin text-muted-foreground" aria-label="Working" />

    <Badge v-if="connection.unreachable" variant="destructive">no connection</Badge>
    <Tooltip v-else-if="connection.frozen">
      <TooltipTrigger as-child>
        <Badge variant="outline" class="border-amber-500 bg-amber-500/10 font-semibold text-amber-700 dark:text-amber-400">
          writes paused<template v-if="connection.retryIn > 0"> · retry in {{ connection.retryIn }} s</template>
        </Badge>
      </TooltipTrigger>
      <TooltipContent>The writes are paused for the switch-over of the database. Reading works.</TooltipContent>
    </Tooltip>
    <Badge v-else variant="outline" class="border-emerald-500/60 text-emerald-700 dark:text-emerald-400">writes open</Badge>

    <Tooltip>
      <TooltipTrigger as-child>
        <Badge
          variant="outline"
          class="tabular-nums"
          :class="connection.database === 'target' ? 'border-emerald-500/60 text-emerald-700 dark:text-emerald-400' : 'border-primary/50'"
        >
          database: {{ connection.database ?? "?" }}
        </Badge>
      </TooltipTrigger>
      <TooltipContent>The database that answered the last request (header X-Database)</TooltipContent>
    </Tooltip>
  </div>
</template>
