/** AWS is not part of the homelab release; build with VITE_ENABLE_AWS=true to bring its page back. */
export const AWS_ENABLED = import.meta.env.VITE_ENABLE_AWS === 'true'
