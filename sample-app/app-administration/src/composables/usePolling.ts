import { onBeforeUnmount, onMounted } from "vue";

/**
 * Calls `load` now and then again after the delay it answers with (milliseconds), as long as the component lives.
 * A page that is open in a background tab asks less often.
 */
export function usePolling(load: () => Promise<number>) {
  let timer: ReturnType<typeof setTimeout> | undefined;
  let alive = true;

  async function run() {
    if (!alive) return;
    let delay = 5000;
    try {
      delay = await load();
    } catch {
      delay = 10000;
    }
    if (document.hidden) delay = Math.max(delay, 15000);
    if (alive) timer = setTimeout(run, delay);
  }

  onMounted(run);
  onBeforeUnmount(() => {
    alive = false;
    clearTimeout(timer);
  });

  /** Asks now (after an action of the user), the polling continues from there. */
  return {
    refresh() {
      clearTimeout(timer);
      void run();
    },
  };
}
