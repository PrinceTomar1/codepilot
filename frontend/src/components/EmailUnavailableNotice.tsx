import { Link } from 'react-router-dom'

/** Shown on email-only pages when the deployment has no mail provider. */
export default function EmailUnavailableNotice({ title }: { title: string }) {
  return (
    <div className="flex min-h-screen items-center justify-center bg-slate-950 px-4">
      <div className="w-full max-w-sm text-center">
        <h1 className="text-xl font-semibold text-slate-100">{title}</h1>
        <p className="mt-2 text-sm text-slate-400">
          This deployment doesn&apos;t send email, so codes and reset links aren&apos;t available. Sign in with
          your password instead.
        </p>
        <Link to="/login" className="mt-6 inline-block font-medium text-brand-400 hover:text-brand-300">
          Back to sign in
        </Link>
      </div>
    </div>
  )
}
