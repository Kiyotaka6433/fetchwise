import { useEffect, useState } from 'react';

export function Code({ text }: { text: string }) {
  const [copied, setCopied] = useState(false);
  useEffect(() => {
    if (copied) {
      const timer = setTimeout(() => setCopied(false), 1500);
      return () => clearTimeout(timer);
    }
  }, [copied]);
  const copy = () => navigator.clipboard.writeText(text).then(() => setCopied(true), () => {
    // Not allowed to use the clipboard. The text can still be selected.
  });
  return (
    <div className="code">
      <code>{text}</code>
      {/* Browsers have no clipboard outside localhost and https. */}
      {navigator.clipboard ? (
        <button type="button" onClick={copy}><span aria-live="polite">{copied ? 'Copied' : 'Copy'}</span></button>
      ) : null}
    </div>
  );
}
