import React, { useEffect, useRef, useState } from 'react';
import { createRoot } from 'react-dom/client';
import './styles.css';

// These query parameters select deterministic test fixtures, not user preferences.
type Fixture = 'baseline' | 'button-name' | 'field-label' | 'tooltip-keyboard' | 'modal-focus' | 'wrapper' | 'missing-target';
const fixtures: Fixture[] = ['baseline', 'button-name', 'field-label', 'tooltip-keyboard', 'modal-focus', 'wrapper', 'missing-target'];
const requested = new URLSearchParams(location.search).get('fixture');
const fixture = fixtures.includes(requested as Fixture) ? requested as Fixture : 'baseline';
const legacyDebt = new URLSearchParams(location.search).get('legacy') === '1';

function PaymentButton() {
  const [payments, setPayments] = useState(0);
  const button = <button type="button" data-testid="payment-button"
    aria-label={fixture === 'button-name' ? undefined : 'Pay now'}
    onClick={() => setPayments(count => count + 1)}>
    <svg aria-hidden="true" width="24" height="24" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2">
      <rect x="2" y="5" width="20" height="14" rx="2" /><path d="M2 10h20M6 15h4" />
    </svg>
  </button>;
  return <section aria-labelledby="button-title" data-component-id="payment-button">
    <h2 id="button-title">Payment button</h2><p>Reach the button with Tab and activate it with Enter or Space.</p>
    {fixture === 'missing-target' ? <p>The payment control was removed in this fixture.</p>
      : fixture === 'wrapper' ? <div className="harmless-wrapper">{button}</div> : button}
    <p role="status" data-testid="payment-status">Payments triggered: {payments}</p>
  </section>;
}

function EmailField() {
  const broken = fixture === 'field-label';
  return <section aria-labelledby="form-title" data-component-id="email-field">
    <h2 id="form-title">Email field</h2><p>The label should identify the input programmatically.</p>
    {broken ? <span className="field-label">Email address</span> : <label htmlFor="email">Email address</label>}
    <input id="email" data-testid="email-input" type="email" autoComplete="email" aria-describedby="email-help" />
    <p id="email-help">Use a demonstration address. Nothing is submitted or stored.</p>
  </section>;
}

function HelpTooltip() {
  const [open, setOpen] = useState(false);
  const broken = fixture === 'tooltip-keyboard';
  return <section aria-labelledby="tooltip-title" data-component-id="help-tooltip">
    <h2 id="tooltip-title">Keyboard tooltip</h2><p>Focus the help button to reveal the explanation. Press Escape to dismiss it.</p>
    <div className="tooltip-anchor" onMouseEnter={() => setOpen(true)} onMouseLeave={() => setOpen(false)}>
      <button type="button" data-testid="tooltip-trigger" aria-describedby={open ? 'help-message' : undefined}
        onFocus={() => { if (!broken) setOpen(true); }} onBlur={() => setOpen(false)}
        onKeyDown={event => { if (event.key === 'Escape') setOpen(false); }}>Payment help</button>
      {open && <div id="help-message" role="tooltip">Your payment details are not saved in this demo.</div>}
    </div>
  </section>;
}

function ConfirmationModal() {
  const dialog = useRef<HTMLDialogElement>(null);
  const opener = useRef<HTMLButtonElement>(null);
  function open() {
    if (fixture === 'modal-focus') {
      // Intentionally broken: show() is non-modal and does not contain focus.
      dialog.current?.show();
    } else {
      dialog.current?.showModal();
    }
  }
  // showModal() makes the page inert, but Chromium lets Tab leave the dialog edges for browser UI.
  // Wrap focus at the first and last controls so it stays inside the dialog.
  function containFocus(event: React.KeyboardEvent<HTMLDialogElement>) {
    if (event.key !== 'Tab') return;
    const focusable = Array.from(event.currentTarget.querySelectorAll<HTMLElement>(
      'button, [href], input, select, textarea, [tabindex]:not([tabindex="-1"])'
    )).filter(element => !element.matches(':disabled'));
    if (focusable.length === 0) return;
    const first = focusable[0];
    const last = focusable[focusable.length - 1];
    if (event.shiftKey && document.activeElement === first) {
      event.preventDefault();
      last.focus();
    } else if (!event.shiftKey && document.activeElement === last) {
      event.preventDefault();
      first.focus();
    }
  }
  return <section aria-labelledby="modal-title" data-component-id="confirmation-modal">
    <h2 id="modal-title">Confirmation dialog</h2><p>Open the dialog, navigate with Tab, and close it with Escape or Cancel.</p>
    <button type="button" ref={opener} data-testid="modal-trigger" onClick={open}>Review payment</button>
    <dialog ref={dialog} aria-labelledby="dialog-title" aria-describedby="dialog-description"
      onKeyDown={fixture === 'modal-focus' ? undefined : containFocus}
      onClose={() => opener.current?.focus()}>
      <h2 id="dialog-title">Confirm demonstration payment</h2>
      <p id="dialog-description">This is a test. No payment will be processed.</p>
      <form method="dialog"><button value="cancel" autoFocus>Cancel</button><button value="confirm">Confirm</button></form>
    </dialog>
    <button type="button" className="secondary" data-testid="outside-dialog">Outside dialog control</button>
  </section>;
}

function App() {
  useEffect(() => { document.documentElement.dataset.harnessReady = 'true'; }, []);
  return <>
    <a className="skip-link" href="#main">Skip to test components</a>
    <header><p className="eyebrow">INCLUSIVECI / TEST FIXTURES</p><h1>Component harness</h1>
      <p>A controlled application for testing selected accessibility regressions.</p>
      <form method="get" className="fixture-picker">
        <label htmlFor="fixture">Test fixture</label>
        <select id="fixture" name="fixture" defaultValue={fixture}>{fixtures.map(value => <option key={value}>{value}</option>)}</select>
        <label className="checkbox"><input name="legacy" type="checkbox" value="1" defaultChecked={legacyDebt} /> Include existing debt</label>
        <button type="submit">Load fixture</button>
      </form>
      <p>Active fixture: <strong data-testid="active-fixture">{fixture}</strong>. Broken fixtures contain intentional defects.</p>
    </header>
    <main id="main" tabIndex={-1} data-testid="harness"><PaymentButton /><EmailField /><HelpTooltip /><ConfirmationModal />
      {legacyDebt && <section aria-labelledby="legacy-title" data-component-id="legacy-debt">
        <h2 id="legacy-title">Existing debt fixture</h2><p>This deliberately unlabeled notes input represents an older issue.</p>
        <input data-testid="legacy-input" type="text" />
      </section>}
    </main>
    <footer>Test coverage is limited to selected rules and authored scenarios. A passing test does not establish complete accessibility.</footer>
  </>;
}

createRoot(document.getElementById('root')!).render(<React.StrictMode><App /></React.StrictMode>);
