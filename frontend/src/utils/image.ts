export const PLACEHOLDER = "/placeholder.svg";

/**
 * Product images are stored 1200 and 400 pixels wide; the saved URL names the large
 * one. Cards and thumbnails get the small one. Other URLs are returned untouched.
 */
export function productImage(url: string | null | undefined, width = 400): string {
    if (!url) return PLACEHOLDER;
    return width <= 400 ? url.replace(/-1200\.jpg$/, "-400.jpg") : url;
}
