import { reactive } from "vue";
import {
  api,
  send,
  type Folder,
  type Label,
  type Mailbox,
  type Message,
  type MessageCreate,
  type MessageSummary,
  type User,
} from "./api/client";

const PAGE = 50;

/** What the page shows. One object, changed only by the functions below. */
export const state = reactive({
  users: [] as User[],
  usersCursor: undefined as string | undefined,
  user: null as User | null,
  mailbox: null as Mailbox | null,
  folders: [] as Folder[],
  labels: [] as Label[],
  /** The folder that is open; null with a search. */
  folderId: null as number | null,
  unreadOnly: false,
  query: "",
  messages: [] as MessageSummary[],
  cursor: undefined as string | undefined,
  selected: null as Message | null,
  loading: false,
  /** A write is on its way (it may wait for the freeze). */
  saving: false,
  error: "",
});

/** Runs an action of the user: marks the page busy and shows what went wrong. */
async function run<T>(action: () => Promise<T>, write = false): Promise<T | undefined> {
  state.error = "";
  if (write) state.saving = true;
  else state.loading = true;
  try {
    return await action();
  } catch (e) {
    state.error = e instanceof Error ? e.message : String(e);
    return undefined;
  } finally {
    if (write) state.saving = false;
    else state.loading = false;
  }
}

export function systemFolder(name: string): Folder | undefined {
  return state.folders.find((f) => f.system && f.name.toLowerCase() === name.toLowerCase());
}

export async function loadUsers(more = false) {
  await run(async () => {
    const page = await send(() =>
      api.GET("/users", { params: { query: { limit: PAGE, cursor: more ? state.usersCursor : undefined } } }),
    );
    state.users = more ? [...state.users, ...page.items] : page.items;
    state.usersCursor = page.nextCursor;
  });
}

export async function selectUser(userId: number) {
  await run(async () => {
    const path = { userId };
    const [user, mailbox, folders, labels] = await Promise.all([
      send(() => api.GET("/users/{userId}", { params: { path } })),
      send(() => api.GET("/users/{userId}/mailbox", { params: { path } })),
      send(() => api.GET("/users/{userId}/folders", { params: { path } })),
      send(() => api.GET("/users/{userId}/labels", { params: { path } })),
    ]);
    state.user = user;
    state.mailbox = mailbox;
    state.folders = folders;
    state.labels = labels;
    state.selected = null;
    state.query = "";
    state.unreadOnly = false;
    state.folderId = null;
  });
  if (state.user?.id === userId) await selectFolder(systemFolder("Inbox")?.id ?? state.folders[0]?.id ?? null);
}

export async function selectFolder(folderId: number | null) {
  state.folderId = folderId;
  state.query = "";
  state.selected = null;
  await loadMessages(false);
}

export async function loadMessages(more: boolean) {
  const user = state.user;
  if (!user) return;
  await run(async () => {
    const page = await send(() =>
      api.GET("/users/{userId}/messages", {
        params: {
          path: { userId: user.id },
          query: {
            limit: PAGE,
            cursor: more ? state.cursor : undefined,
            folderId: state.folderId ?? undefined,
            unread: state.unreadOnly || undefined,
          },
        },
      }),
    );
    state.messages = more ? [...state.messages, ...page.items] : page.items;
    state.cursor = page.nextCursor;
  });
}

export async function toggleUnreadOnly() {
  state.unreadOnly = !state.unreadOnly;
  await loadMessages(false);
}

export async function search(query: string) {
  const user = state.user;
  state.query = query.trim();
  if (!user) return;
  if (state.query.length < 3) {
    await selectFolder(state.folderId ?? systemFolder("Inbox")?.id ?? null);
    return;
  }
  state.folderId = null;
  state.selected = null;
  await run(async () => {
    const found = await send(() =>
      api.GET("/users/{userId}/messages/search", {
        params: { path: { userId: user.id }, query: { q: state.query, limit: 100 } },
      }),
    );
    state.messages = found;
    state.cursor = undefined;
  });
}

async function refreshCounters() {
  const user = state.user;
  if (!user) return;
  const path = { userId: user.id };
  const [mailbox, folders] = await Promise.all([
    send(() => api.GET("/users/{userId}/mailbox", { params: { path } })),
    send(() => api.GET("/users/{userId}/folders", { params: { path } })),
  ]);
  state.mailbox = mailbox;
  state.folders = folders;
}

function replaceSummary(message: Message) {
  const i = state.messages.findIndex((m) => m.id === message.id);
  if (i >= 0) state.messages[i] = message;
}

export async function open(messageId: number) {
  const user = state.user;
  if (!user) return;
  await run(async () => {
    const path = { userId: user.id, messageId };
    let message = await send(() => api.GET("/users/{userId}/messages/{messageId}", { params: { path } }));
    state.selected = message;
    if (!message.read) {
      // Opening a message reads it. This is a write: during a switch-over it waits for the freeze, the message stays open.
      state.saving = true;
      try {
        message = await send(() =>
          api.PATCH("/users/{userId}/messages/{messageId}", { params: { path }, body: { read: true } }),
        );
        state.selected = message;
        replaceSummary(message);
        await refreshCounters();
      } finally {
        state.saving = false;
      }
    }
  });
}

export async function update(message: Message, change: { read?: boolean; starred?: boolean; folderId?: number }) {
  const user = state.user;
  if (!user) return;
  await run(async () => {
    const updated = await send(() =>
      api.PATCH("/users/{userId}/messages/{messageId}", {
        params: { path: { userId: user.id, messageId: message.id } },
        body: change,
      }),
    );
    if (change.folderId !== undefined && state.folderId !== null && change.folderId !== state.folderId) {
      state.messages = state.messages.filter((m) => m.id !== message.id);
      state.selected = null;
    } else {
      state.selected = updated;
      replaceSummary(updated);
    }
    await refreshCounters();
  }, true);
}

export async function remove(message: Message) {
  const user = state.user;
  if (!user) return;
  await run(async () => {
    await send(() =>
      api.DELETE("/users/{userId}/messages/{messageId}", {
        params: { path: { userId: user.id, messageId: message.id } },
      }),
    );
    state.messages = state.messages.filter((m) => m.id !== message.id);
    state.selected = null;
    await refreshCounters();
  }, true);
}

/** Stores a message that the user wrote in the folder Sent. Returns whether it worked. */
export async function compose(draft: { to: string; subject: string; body: string }): Promise<boolean> {
  const user = state.user;
  if (!user) return false;
  const body: MessageCreate = {
    from: state.mailbox?.address ?? `${user.username}@mail.example`,
    recipients: [{ address: draft.to.trim(), kind: "to" }],
    subject: draft.subject,
    body: draft.body,
    folderId: systemFolder("Sent")?.id,
    read: true,
  };
  const created = await run(
    () => send(() => api.POST("/users/{userId}/messages", { params: { path: { userId: user.id } }, body })),
    true,
  );
  if (!created) return false;
  await run(async () => {
    await refreshCounters();
    if (state.folderId === created.folderId) await loadMessages(false);
  });
  return true;
}

export async function createUser(username: string, displayName: string): Promise<boolean> {
  const created = await run(() => send(() => api.POST("/users", { body: { username, displayName } })), true);
  if (!created) return false;
  await loadUsers();
  await selectUser(created.id);
  return true;
}
