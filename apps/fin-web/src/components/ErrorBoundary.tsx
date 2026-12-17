import { Component, type ErrorInfo, type ReactNode } from "react";

import { errorMessage } from "../lib/api";
import { Button } from "./ui";

interface Props {
  children: ReactNode;
}

interface State {
  error: Error | null;
}

export class ErrorBoundary extends Component<Props, State> {
  state: State = { error: null };

  static getDerivedStateFromError(error: Error): State {
    return { error };
  }

  componentDidCatch(error: Error, info: ErrorInfo): void {
    console.error("Unhandled UI error", error, info.componentStack);
  }

  render(): ReactNode {
    if (this.state.error) {
      return (
        <div className="mx-auto flex max-w-lg flex-col items-center px-4 py-20 text-center">
          <h1 className="text-xl font-semibold text-slate-900">This page could not load</h1>
          <p className="mt-2 text-sm text-slate-600">{errorMessage(this.state.error)}</p>
          <Button className="mt-6" onClick={() => window.location.reload()}>
            Reload the app
          </Button>
        </div>
      );
    }
    return this.props.children;
  }
}
