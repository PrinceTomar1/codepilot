/** Shown wherever we've just emailed a code: a first email from a new sender often lands in Spam. */
export default function SpamHint() {
  return (
    <p className="text-center text-xs text-slate-500">
      Not there within a minute? Check your Spam and Promotions folders.
    </p>
  )
}
