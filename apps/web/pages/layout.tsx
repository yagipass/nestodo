import {
  useEffect,
  useLayoutEffect,
  useRef,
  useState,
  type ComponentProps,
  type MouseEvent,
  type ReactNode,
  type RefObject,
} from "react";
import { Link, useRouter, useShared } from "@void/react";
import { startAnalytics } from "../src/analytics";
import { Icon } from "../src/icons";
import type { Profile } from "../src/profiles";
import "../src/fonts.css";
import "../src/styles.css";

type Shortcut = [action: string, keys: string, note?: string];

const SHORTCUTS: { name: string; shortcuts: Shortcut[] }[] = [
  {
    name: "Editing",
    shortcuts: [
      ["New item", "Enter"],
      ["Complete / reopen", "Ctrl/⌘ Enter"],
      ["Join with item above", "⌫", "at start"],
      ["Delete with children", "Ctrl/⌘ ⇧ ⌫"],
      ["Set an icon", "Ctrl/⌘ ⇧ E"],
      ["Undo", "Ctrl/⌘ Z"],
    ],
  },
  {
    name: "Comments",
    shortcuts: [
      ["Open the item's comments", "⇧ Enter"],
      ["Post", "Enter / Ctrl/⌘ Enter", "in a comment"],
      ["New line", "⇧ Enter", "in a comment"],
      ["Back to the item", "Esc", "in the comment box"],
      ["Stop editing a comment", "Esc", "while editing"],
      ["Close the comments", "Esc", "on an item"],
    ],
  },
  {
    name: "Structure",
    shortcuts: [
      ["Indent / outdent", "Tab / ⇧ Tab"],
      ["Move up / down", "Alt ⇧ ↑ / ↓"],
      ["Move up / down", "Ctrl/⌘ ⇧ ↑ / ↓"],
      ["Move under another item", "Ctrl/⌘ ⇧ M"],
      ["Collapse / expand", "Ctrl/⌘ ↑ / ↓"],
      ["Toggle collapse", "Ctrl Space"],
    ],
  },
  {
    name: "Navigation & view",
    shortcuts: [
      ["Previous / next item", "↑ / ↓"],
      ["Previous / next item", "Ctrl P / Ctrl N"],
      ["Show / hide completed", "Ctrl/⌘ O"],
      ["Jump to a todo", "Ctrl/⌘ K"],
      ["Search", "/", "outside an item"],
      ["Next / previous match", "Enter / ⇧ Enter", "in search"],
    ],
  },
];

function isOnBackdrop(event: MouseEvent<HTMLDialogElement>) {
  if (event.target !== event.currentTarget) return false;
  const box = event.currentTarget.getBoundingClientRect();
  return (
    event.clientX < box.left ||
    event.clientX > box.right ||
    event.clientY < box.top ||
    event.clientY > box.bottom
  );
}

export function useBackdropClose(): Pick<ComponentProps<"dialog">, "onPointerDown" | "onClick"> {
  const pressedBackdrop = useRef(false);
  return {
    onPointerDown: (event) => {
      pressedBackdrop.current = isOnBackdrop(event);
    },
    onClick: (event) => {
      if (pressedBackdrop.current && isOnBackdrop(event)) event.currentTarget.close();
    },
  };
}

function ShortcutsDialog({
  ref,
  onClose,
}: {
  ref: RefObject<HTMLDialogElement | null>;
  onClose: () => void;
}) {
  const backdrop = useBackdropClose();

  return (
    <dialog
      ref={ref}
      className="shortcuts"
      aria-labelledby="shortcuts-title"
      onClose={onClose}
      {...backdrop}
    >
      <div className="shortcuts-head">
        <h2 id="shortcuts-title">Keyboard shortcuts</h2>
        <button
          type="button"
          className="icon-button"
          aria-label="Close"
          onClick={() => ref.current?.close()}
        >
          <Icon name="close" size={18} />
        </button>
      </div>
      <div className="shortcuts-groups">
        {SHORTCUTS.map(({ name, shortcuts }) => (
          <section key={name}>
            <h3>{name}</h3>
            <ul>
              {shortcuts.map(([action, keys, note]) => (
                <li key={`${action} ${keys}`}>
                  {action}
                  <span className="shortcut-keys">
                    {keys
                      .split(" ")
                      .map((key, index) =>
                        key === "/" && index > 0 ? (
                          <span key={index}>/</span>
                        ) : (
                          <kbd key={index}>{key}</kbd>
                        ),
                      )}
                    {note && <span>{note}</span>}
                  </span>
                </li>
              ))}
            </ul>
          </section>
        ))}
      </div>
    </dialog>
  );
}

function SignOutDialog({ onClose }: { onClose: () => void }) {
  const dialog = useRef<HTMLDialogElement>(null);
  const action = useRef<HTMLButtonElement>(null);
  const backdrop = useBackdropClose();

  useLayoutEffect(() => {
    dialog.current?.showModal();
    action.current?.focus();
  }, []);

  return (
    <dialog
      ref={dialog}
      className="confirm"
      aria-labelledby="sign-out-title"
      onClose={onClose}
      {...backdrop}
    >
      <h2 id="sign-out-title">Sign out of Nestodo?</h2>
      <div className="confirm-actions">
        <button type="button" className="pill" onClick={() => dialog.current?.close()}>
          Cancel
        </button>
        <button
          ref={action}
          type="button"
          className="pill primary"
          onClick={() => window.location.assign("/cdn-cgi/access/logout")}
        >
          Sign out
        </button>
      </div>
    </dialog>
  );
}

export function Avatar({ url, size }: { url: string | null; size: number }) {
  const [broken, setBroken] = useState<string | null>(null);
  if (url === null || broken === url) return <Icon name="account" size={Math.round(size * 0.75)} />;
  return (
    <img
      className="avatar"
      src={url}
      alt=""
      width={size}
      height={size}
      onError={() => setBroken(url)}
    />
  );
}

function AccountMenu({ profile }: { profile: Profile | null }) {
  const { path } = useRouter();
  const [open, setOpen] = useState(false);
  const [signingOut, setSigningOut] = useState(false);
  const root = useRef<HTMLDivElement>(null);
  const button = useRef<HTMLButtonElement>(null);
  const shortcuts = useRef<HTMLDialogElement>(null);

  useEffect(() => {
    if (!open) return;
    const onPointerDown = (event: PointerEvent) => {
      if (!root.current?.contains(event.target as Node)) setOpen(false);
    };
    const onKeyDown = (event: KeyboardEvent) => {
      if (event.key !== "Escape") return;
      setOpen(false);
      button.current?.focus();
    };
    document.addEventListener("pointerdown", onPointerDown);
    document.addEventListener("keydown", onKeyDown);
    return () => {
      document.removeEventListener("pointerdown", onPointerDown);
      document.removeEventListener("keydown", onKeyDown);
    };
  }, [open]);

  return (
    <div className="account" ref={root}>
      <button
        ref={button}
        type="button"
        className="icon-button"
        aria-label="Account"
        aria-expanded={open}
        aria-controls="account-menu"
        onClick={() => setOpen(!open)}
      >
        <Avatar url={profile?.avatarUrl ?? null} size={26} />
      </button>
      <div id="account-menu" className="account-menu" hidden={!open}>
        <Link
          href="/stats"
          aria-current={path === "/stats" ? "page" : undefined}
          onClick={() => setOpen(false)}
        >
          <Icon name="stats" size={18} />
          Stats
        </Link>
        <Link
          href="/settings"
          aria-current={path === "/settings" ? "page" : undefined}
          onClick={() => setOpen(false)}
        >
          <Icon name="settings" size={18} />
          Settings
        </Link>
        <button
          type="button"
          aria-haspopup="dialog"
          onClick={() => {
            setOpen(false);
            shortcuts.current?.showModal();
          }}
        >
          <Icon name="help" size={18} />
          Help
        </button>
        <hr />
        <button
          type="button"
          aria-haspopup="dialog"
          onClick={() => {
            setOpen(false);
            setSigningOut(true);
          }}
        >
          <Icon name="signOut" size={18} />
          Sign out
        </button>
      </div>
      <ShortcutsDialog ref={shortcuts} onClose={() => button.current?.focus()} />
      {signingOut && (
        <SignOutDialog
          onClose={() => {
            setSigningOut(false);
            button.current?.focus();
          }}
        />
      )}
    </div>
  );
}

export function AppHeader({ children }: { children?: ReactNode }) {
  const auth = useShared()?.auth;
  const user = auth?.user ?? null;

  return (
    <header className="app-header">
      <Link href="/" className="brand">
        <img src="/icon.svg" alt="" width="32" height="32" />
        <span className="brand-name">Nestodo</span>
      </Link>
      {children}
      {user && <AccountMenu profile={auth?.profile ?? null} />}
    </header>
  );
}

export function PageHeading({ children }: { children: ReactNode }) {
  return (
    <div className="page-heading">
      <Link href="/" className="icon-button" aria-label="Back">
        <Icon name="back" size={20} />
      </Link>
      <h1>{children}</h1>
    </div>
  );
}

export default function Layout({ children }: { children: ReactNode }) {
  useEffect(() => {
    void startAnalytics();
  }, []);
  return <div className="app">{children}</div>;
}
