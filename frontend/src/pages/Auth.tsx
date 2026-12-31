import { useState, type ReactNode } from 'react';
import { Link } from 'react-router-dom';
import { Field, Form } from '../components/ui';
import { useSession } from '../hooks/session';
import { api } from '../services/api';

function Card({ title, children }: { title: string; children: ReactNode }) {
  return <main className="auth"><div className="card"><div className="brand"><img src="/icon.svg" alt="" width="28" height="28" />Collab</div><h1>{title}</h1>{children}</div></main>;
}

const PASSWORD = { type: 'password', name: 'password', label: 'Password', required: true, autoComplete: 'new-password', minLength: 10, hint: 'At least 10 characters' } as const;

export function Login() {
  const { enter } = useSession();
  return (
    <Card title="Sign in">
      <Form label="Sign in" submit={(d) => enter('/auth/login', { login: d.get('login'), password: d.get('password') })}>
        <Field label="Email or username" name="login" autoComplete="username" required autoFocus />
        <Field label="Password" name="password" type="password" autoComplete="current-password" required />
      </Form>
      <p><Link to="/forgot-password">Forgot your password?</Link></p>
      <p>New here? <Link to="/register">Create an account</Link></p>
    </Card>
  );
}

export function Register() {
  const { enter } = useSession();
  return (
    <Card title="Create your account">
      <Form label="Create account" submit={(d) => enter('/auth/register', Object.fromEntries(d))}>
        <Field label="Your name" name="displayName" autoComplete="name" required maxLength={80} autoFocus />
        <Field label="Username" name="username" autoComplete="username" required hint="Colleagues find you by this name" />
        <Field label="Email" name="email" type="email" autoComplete="email" required maxLength={254} />
        <Field {...PASSWORD} />
      </Form>
      <p>Already registered? <Link to="/login">Sign in</Link></p>
    </Card>
  );
}

export function ForgotPassword() {
  const [sent, setSent] = useState(false);
  return (
    <Card title="Reset your password">
      {sent
        ? <p role="status">If an account with this address exists, a link is on its way. It works once and for a short time.</p>
        : <Form label="Send link" submit={async (d) => { await api.post('/auth/password/forgot', { email: d.get('email') }); setSent(true); }}><Field label="Email" name="email" type="email" required autoFocus /></Form>}
      <p><Link to="/login">Back to sign in</Link></p>
    </Card>
  );
}

export function ResetPassword() {
  // The token is behind the #, so it never appears in a server log.
  const [token] = useState(() => location.hash.slice(1));
  const [done, setDone] = useState(false);
  return (
    <Card title="Choose a new password">
      {done
        ? <p role="status">Your password was changed and all devices were signed out. <a href="/login">Sign in</a></p>
        : <Form label="Change password" submit={async (d) => { await api.post('/auth/password/reset', { token, password: d.get('password') }); history.replaceState(null, '', '/reset-password'); setDone(true); }}><Field {...PASSWORD} label="New password" autoFocus /></Form>}
    </Card>
  );
}
