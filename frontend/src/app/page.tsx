"use client";

import { Suspense, useEffect, useState } from "react";
import Link from "next/link";
import { useSearchParams } from "next/navigation";
import { apiUrl } from "./lib/api";
import { useAuth } from "./components/AuthProvider";

// The backend sends a failed login back here with ?error=<code>. The code itself is never shown:
// unknown codes get the generic message.
function loginErrorMessage(code: string): string {
  if (code === "not_invited") {
    return "This app is invite-only and your email is not on the list. If you were invited and used GitHub, make your email public in your GitHub profile, or continue with Google.";
  }

  if (code === "access_denied") {
    return "You cancelled the login. You can try again.";
  }

  return "We couldn't log you in. Please try again.";
}

function LoginErrorMessage() {
  const searchParams = useSearchParams();
  const code = searchParams.get("error");

  if (!code) {
    return null;
  }

  return (
    <p className="mt-6 rounded-lg border border-border px-4 py-3 text-sm text-muted-foreground">
      {loginErrorMessage(code)}
    </p>
  );
}

const steps = [
  {
    title: "Snap the receipt",
    description: "Take a photo with your phone, or upload an image or a one-page PDF.",
  },
  {
    title: "It reads it for you",
    description: "In a few seconds, the amount, the date and what you bought are filled in from the receipt.",
  },
  {
    title: "Sorted into a category",
    description:
      "Each spend lands in a category, following your own classification rules. The monthly summary shows where your money goes.",
  },
];

// A screen recording from an iPhone: the spends list, a photo of a receipt, and the spend filled in.
// Shown at phone width, inside a phone-like frame, so it does not take over the page.
function DemoVideo() {
  return (
    <div className="mx-auto w-64 md:w-72 rounded-[2.5rem] border-[10px] border-foreground bg-foreground shadow-xl overflow-hidden">
      <video
        src="/demo.mp4"
        poster="/demo-poster.jpg"
        width={720}
        height={1558}
        autoPlay
        muted
        loop
        playsInline
        aria-label="Demo: a photo of a supermarket receipt becomes a spend with its category, amount, date and description"
        className="block w-full h-auto rounded-[1.75rem]"
      />
    </div>
  );
}

type Provider = "google" | "github";

function GoogleIcon() {
  return (
    <svg className="h-5 w-5" viewBox="0 0 24 24">
      <path d="M22.56 12.25c0-.78-.07-1.53-.2-2.25H12v4.26h5.92a5.06 5.06 0 01-2.2 3.32v2.77h3.57c2.08-1.92 3.28-4.74 3.28-8.1z" fill="#4285F4" />
      <path d="M12 23c2.97 0 5.46-.98 7.28-2.66l-3.57-2.77c-.98.66-2.23 1.06-3.71 1.06-2.86 0-5.29-1.93-6.16-4.53H2.18v2.84C3.99 20.53 7.7 23 12 23z" fill="#34A853" />
      <path d="M5.84 14.09c-.22-.66-.35-1.36-.35-2.09s.13-1.43.35-2.09V7.07H2.18C1.43 8.55 1 10.22 1 12s.43 3.45 1.18 4.93l2.85-2.22.81-.62z" fill="#FBBC05" />
      <path d="M12 5.38c1.62 0 3.06.56 4.21 1.64l3.15-3.15C17.45 2.09 14.97 1 12 1 7.7 1 3.99 3.47 2.18 7.07l3.66 2.84c.87-2.6 3.3-4.53 6.16-4.53z" fill="#EA4335" />
    </svg>
  );
}

function GithubIcon() {
  return (
    <svg className="h-5 w-5" fill="currentColor" viewBox="0 0 24 24">
      <path d="M12 0c-6.626 0-12 5.373-12 12 0 5.302 3.438 9.8 8.207 11.387.599.111.793-.261.793-.577v-2.234c-3.338.726-4.033-1.416-4.033-1.416-.546-1.387-1.333-1.756-1.333-1.756-1.089-.745.083-.729.083-.729 1.205.084 1.839 1.237 1.839 1.237 1.07 1.834 2.807 1.304 3.492.997.107-.775.418-1.305.762-1.604-2.665-.305-5.467-1.334-5.467-5.931 0-1.311.469-2.381 1.236-3.221-.124-.303-.535-1.524.117-3.176 0 0 1.008-.322 3.301 1.23.957-.266 1.983-.399 3.003-.404 1.02.005 2.047.138 3.006.404 2.291-1.552 3.297-1.23 3.297-1.23.653 1.653.242 2.874.118 3.176.77.84 1.235 1.911 1.235 3.221 0 4.609-2.807 5.624-5.479 5.921.43.372.823 1.102.823 2.222v3.293c0 .319.192.694.801.576 4.765-1.589 8.199-6.086 8.199-11.386 0-6.627-5.373-12-12-12z" />
    </svg>
  );
}

type LoginButtonProps = {
  label: string;
  icon: React.ReactNode;
  showSpinner: boolean;
  disabled: boolean;
  onClick: () => void;
};

// The spinner takes the icon's place, so the button keeps its size.
function LoginButton({ label, icon, showSpinner, disabled, onClick }: LoginButtonProps) {
  return (
    <button
      onClick={onClick}
      disabled={disabled}
      className="flex items-center justify-center gap-3 px-6 py-3 rounded-lg border border-border text-sm font-medium enabled:hover:bg-accent disabled:opacity-60 transition"
    >
      {showSpinner ? (
        <span
          aria-hidden="true"
          className="h-5 w-5 animate-spin rounded-full border-2 border-border border-t-foreground"
        />
      ) : (
        icon
      )}
      {label}
    </button>
  );
}

export default function HomePage() {
  const { user, isLoading } = useAuth();
  // Set on click: the page stays as it is until the browser reaches the provider, and without
  // feedback users click again, which starts the login over.
  const [redirectingTo, setRedirectingTo] = useState<Provider | null>(null);

  // Going back from the provider's page can restore this page from the browser's back/forward cache,
  // with the buttons still disabled.
  useEffect(() => {
    function handlePageShow(event: PageTransitionEvent) {
      if (event.persisted) {
        setRedirectingTo(null);
      }
    }

    window.addEventListener("pageshow", handlePageShow);
    return () => window.removeEventListener("pageshow", handlePageShow);
  }, []);

  function login(provider: Provider) {
    setRedirectingTo(provider);
    window.location.href = apiUrl(`/oauth2/authorization/${provider}`);
  }

  // The landing page does not wait for the session check, so it shows at once even when the backend
  // is slow or down. The buttons do wait: after a login the backend sends the user back here, and
  // until AuthProvider sends them to /spends a click would start a new login. A failed check (backend
  // down) also ends the wait, and the buttons become clickable.
  const buttonsDisabled = isLoading || redirectingTo !== null;

  if (user) {
    return null;
  }

  return (
    <div className="flex flex-col min-h-[calc(100dvh-56px)]">
      <div className="flex-1">
        <section className="mx-auto max-w-5xl px-6 py-12 md:py-20 grid gap-12 md:grid-cols-2 md:items-center">
          <div className="max-w-md">
            <h1 className="text-4xl md:text-5xl font-bold tracking-tight">
              Turn a photo of a receipt into an expense.
            </h1>

            <p className="mt-4 text-lg text-muted-foreground">
              Spendtracker reads your receipts, fills in each spend and sorts it into a category. Know where
              your money goes without typing it in.
            </p>

            <Suspense fallback={null}>
              <LoginErrorMessage />
            </Suspense>

            <div className="mt-8 flex flex-col gap-3">
              <LoginButton
                label={redirectingTo === "google" ? "Redirecting to Google…" : "Continue with Google"}
                icon={<GoogleIcon />}
                showSpinner={isLoading || redirectingTo === "google"}
                disabled={buttonsDisabled}
                onClick={() => login("google")}
              />

              <LoginButton
                label={redirectingTo === "github" ? "Redirecting to GitHub…" : "Continue with GitHub"}
                icon={<GithubIcon />}
                showSpinner={isLoading || redirectingTo === "github"}
                disabled={buttonsDisabled}
                onClick={() => login("github")}
              />
            </div>
          </div>

          <DemoVideo />
        </section>

        <section className="border-t border-border bg-muted">
          <div className="mx-auto max-w-5xl px-6 py-12 md:py-16">
            <h2 className="text-2xl font-bold tracking-tight">How it works</h2>

            <ol className="mt-8 grid gap-8 md:grid-cols-3">
              {steps.map((step, index) => (
                <li key={step.title}>
                  <span className="flex h-8 w-8 items-center justify-center rounded-full bg-primary text-sm font-semibold text-primary-foreground">
                    {index + 1}
                  </span>
                  <h3 className="mt-4 font-semibold">{step.title}</h3>
                  <p className="mt-2 text-sm text-muted-foreground">{step.description}</p>
                </li>
              ))}
            </ol>
          </div>
        </section>
      </div>

      <footer className="py-6 text-center">
        <div className="flex justify-center gap-6 text-sm text-muted-foreground">
          <Link href="/privacy" className="hover:text-foreground transition">
            Privacy Policy
          </Link>
          <Link href="/terms" className="hover:text-foreground transition">
            Terms of Service
          </Link>
        </div>
      </footer>
    </div>
  );
}
