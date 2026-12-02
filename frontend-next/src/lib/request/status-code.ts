export function getStatusColor(
  value: number,
): Record<"text" | "bg" | "border", string> {
  if (value < 100 || value >= 600)
    return {
      text: "text-ink-4",
      bg: "bg-surface-sunken",
      border: "border-border",
    };
  switch (value.toString().charAt(0)) {
    case "1":
      return {
        text: "text-primary",
        bg: "bg-primary-soft",
        border: "border-primary-border",
      };
    case "2":
      return {
        text: "text-success",
        bg: "bg-success-soft",
        border: "border-success-border",
      };
    case "3":
      return {
        text: "text-warning",
        bg: "bg-warning-soft",
        border: "border-warning-border",
      };
    case "4":
      return {
        text: "text-brand",
        bg: "bg-brand-soft",
        border: "border-brand-border",
      };
    case "5":
      return {
        text: "text-danger",
        bg: "bg-danger-soft",
        border: "border-danger-border",
      };
    default:
      return {
        text: "text-ink-4",
        bg: "bg-surface-sunken",
        border: "border-border",
      };
  }
}
