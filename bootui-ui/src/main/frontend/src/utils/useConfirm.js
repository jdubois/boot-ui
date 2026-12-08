import {reactive} from 'vue'

/**
 * Branded, accessible confirmation prompt — a styled replacement for the native
 * `window.confirm()` used to guard destructive actions (restarting a container,
 * deleting a file, running a migration, clearing a buffer).
 *
 * A single {@link ConfirmDialog} is mounted once at the app root and reads the
 * shared {@link confirmState}. Any panel calls `confirm(options)` and awaits a
 * boolean, so call sites stay a drop-in swap for `if (!confirm(...)) return`:
 *
 * ```js
 * const {confirm} = useConfirm()
 * if (!(await confirm({title: 'Restart container?', danger: true}))) return
 * ```
 */

const DEFAULTS = {
  title: 'Are you sure?',
  message: '',
  // Optional resource the action targets, rendered as a monospace chip
  // (a container id, file name, property key, …).
  resource: '',
  confirmLabel: 'Confirm',
  cancelLabel: 'Cancel',
  // `danger` gives the confirm button the red "earned-red" treatment and a
  // warning glyph; `irreversible` adds an explicit "cannot be undone" note.
  danger: false,
  irreversible: false,
  // Optional single-line text input (for example, a dismissal note).
  inputLabel: '',
  inputPlaceholder: '',
  inputHint: '',
  inputRequired: false,
  inputMaxLength: 200
}

export const confirmState = reactive({
  open: false,
  options: {...DEFAULTS},
  inputValue: '',
  lastInputValue: '',
  inputError: ''
})

let resolver = null

/**
 * Resolve the in-flight prompt (if any) and close the dialog. Called by the
 * dialog component for the confirm button, cancel button, Escape, and backdrop.
 *
 * @param {boolean} result
 * @returns {boolean} true when the dialog settled, false when blocked by required input
 */
export function settleConfirm(result) {
  if (!confirmState.open && !resolver) return false
  if (result && confirmState.options.inputLabel && confirmState.options.inputRequired) {
    if (!confirmState.inputValue.trim()) {
      confirmState.inputError =
        'Enter a note naming the control or constraint that makes this finding acceptable and where it is.'
      return false
    }
  }
  confirmState.lastInputValue = result ? confirmState.inputValue : ''
  confirmState.inputError = ''
  confirmState.open = false
  const resolve = resolver
  resolver = null
  if (resolve) resolve(Boolean(result))
  return true
}

export function useConfirm() {
  /**
   * Show the confirmation dialog and resolve to the user's choice.
   *
   * @param {Partial<typeof DEFAULTS>} [options]
   * @returns {Promise<boolean>} true when confirmed, false when dismissed
   */
  function confirm(options = {}) {
    // Defensively settle a prior prompt so we never strand a pending promise.
    if (resolver) {
      const previous = resolver
      resolver = null
      previous(false)
    }
    // Accept a bare string as shorthand for `{message}`.
    const normalized = typeof options === 'string' ? {message: options} : options
    confirmState.options = {...DEFAULTS, ...normalized}
    confirmState.inputValue = ''
    confirmState.lastInputValue = ''
    confirmState.inputError = ''
    confirmState.open = true
    return new Promise((resolve) => {
      resolver = resolve
    })
  }

  return {confirm}
}
