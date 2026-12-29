// src/pages/AddProduct.jsx

import { useState } from "react";
import type { ChangeEvent, FormEvent } from "react";
import api from "../api/axios";
import type { ProductCategory, ProductPayload } from "../api/types";
import { errorMessage } from "../utils/format";
import { queryClient } from "../api/queryClient";
import { toast } from "sonner";
import ReadOnlyNotice from "../components/admin/ReadOnlyNotice";
import { PRODUCT_CATEGORIES } from "../constants/categories";
import GalleryUploader from "../components/GalleryUploader";

// Price and quantity stay strings while the user types; they become numbers on submit.
interface ProductForm {
    name: string;
    description: string;
    brand: string;
    price: string;
    category: ProductCategory | "";
    available: boolean;
    quantity: string;
}

const EMPTY_FORM: ProductForm = {
    name: "",
    description: "",
    brand: "",
    price: "",
    category: "",
    available: false,
    quantity: "",
};

export default function AddProduct() {
    const [product, setProduct] = useState<ProductForm>(EMPTY_FORM);
    const [image, setImage] = useState<File | null>(null);
    const [preview, setPreview] = useState<string | null>(null);
    const [fileSize, setFileSize] = useState<string | null>(null);
    const [isSubmitting, setIsSubmitting] = useState(false);
    const [images, setImages] = useState<string[]>([]);
    const [galleryBusy, setGalleryBusy] = useState(false);

    const handleChange = (
        e: ChangeEvent<HTMLInputElement | HTMLTextAreaElement | HTMLSelectElement>,
    ) => {
        const { name, value, type } = e.target;
        const checked = e.target instanceof HTMLInputElement && e.target.checked;
        setProduct((prev) => ({
            ...prev,
            [name]: type === "checkbox" ? checked : value,
        }));
    };

    const handleImageChange = (e: ChangeEvent<HTMLInputElement>) => {
        const file = e.target.files?.[0];
        if (!file) return;

        const maxSize = 4 * 1024 * 1024; // 4MB: a Lambda request can be 6MB at most, and the image grows by a third on the way
        const sizeInMB = (file.size / (1024 * 1024)).toFixed(2);

        if (file.size > maxSize) {
            toast.error(
                `File size is ${sizeInMB} MB. Please upload a file smaller than 4 MB.`,
            );
            setImage(null);
            setPreview(null);
            setFileSize(null);
            return;
        }

        setImage(file);
        setPreview(URL.createObjectURL(file));
        setFileSize(sizeInMB);
    };

    const handleSubmit = async (e: FormEvent<HTMLFormElement>) => {
        e.preventDefault();
        if (isSubmitting) return;
        if (galleryBusy) {
            toast.error("Wait for the gallery images to finish uploading");
            return;
        }
        if (product.category === "") return; // the select is required, so this only narrows the type
        setIsSubmitting(true);

        try {
            let imageUrl: string | undefined;

            if (image) {
                const formData = new FormData();
                formData.append("image", image);

                const imageRes = await api.post<string>("/upload-image", formData, {
                    headers: { "Content-Type": "multipart/form-data" },
                });

                if (imageRes.status === 200) {
                    imageUrl = imageRes.data;
                } else {
                    toast.error("Image upload failed");
                    setIsSubmitting(false);
                    return;
                }
            }

            const productWithImage: ProductPayload = {
                name: product.name,
                description: product.description,
                brand: product.brand,
                price: Number(product.price),
                category: product.category,
                available: product.available,
                quantity: product.quantity === "" ? undefined : Number(product.quantity),
                imageUrl,
                images,
            };

            const response = await api.post("/product", productWithImage);
            if (response.status === 201) {
            void queryClient.invalidateQueries({ queryKey: ["products"] });
            void queryClient.invalidateQueries({ queryKey: ["admin"] });
                toast.success("Product added");
                setProduct(EMPTY_FORM);
                setImage(null);
                setPreview(null);
                setFileSize(null);
                setImages([]);
            } else {
                toast.error("Failed to add product.");
            }
        } catch (err) {
            console.error(err);
            toast.error(errorMessage(err, "Something went wrong"));
        } finally {
            setIsSubmitting(false);
        }
    };

    return (
        <div className="min-h-screen flex flex-col items-center justify-center p-4">
            <ReadOnlyNotice />
            <form
                onSubmit={handleSubmit}
                className="bg-white border-4 border-black rounded-3xl shadow-[8px_8px_0px_0px_black] p-8 w-full max-w-lg space-y-6"
            >
                <h1 className="text-3xl font-extrabold text-center mb-6 text-black">
                    {isSubmitting ? "Adding Product..." : "Add New Product"}
                </h1>

                <div>
                    <label htmlFor="product-name" className="block text-black font-semibold mb-2">
                        Product Name
                    </label>
                    <input
                        id="product-name"
                        type="text"
                        name="name"
                        value={product.name}
                        onChange={handleChange}
                        className="w-full p-3 border-2 border-black rounded-xl bg-[#e0e0e0] focus:outline-none focus-visible:outline-4 focus-visible:outline-offset-2 focus-visible:outline-rose-500"
                        required
                    />
                </div>

                <div>
                    <label htmlFor="product-description" className="block text-black font-semibold mb-2">
                        Description
                    </label>
                    <textarea
                        id="product-description"
                        name="description"
                        value={product.description}
                        onChange={handleChange}
                        className="w-full p-3 border-2 border-black rounded-xl bg-[#e0e0e0] focus:outline-none focus-visible:outline-4 focus-visible:outline-offset-2 focus-visible:outline-rose-500"
                        required
                    />
                </div>

                <div>
                    <label htmlFor="product-brand" className="block text-black font-semibold mb-2">
                        Brand
                    </label>
                    <input
                        id="product-brand"
                        type="text"
                        name="brand"
                        value={product.brand}
                        onChange={handleChange}
                        className="w-full p-3 border-2 border-black rounded-xl bg-[#e0e0e0] focus:outline-none focus-visible:outline-4 focus-visible:outline-offset-2 focus-visible:outline-rose-500"
                        required
                    />
                </div>

                <div>
                    <label htmlFor="product-price" className="block text-black font-semibold mb-2">
                        Price
                    </label>
                    <input
                        id="product-price"
                        type="number"
                        name="price"
                        value={product.price}
                        onChange={handleChange}
                        className="w-full p-3 border-2 border-black rounded-xl bg-[#e0e0e0] focus:outline-none focus-visible:outline-4 focus-visible:outline-offset-2 focus-visible:outline-rose-500"
                        required
                    />
                </div>

                <div>
                    <label htmlFor="product-category" className="block text-black font-semibold mb-2">
                        Category
                    </label>
                    <select
                        id="product-category"
                        name="category"
                        value={product.category}
                        onChange={handleChange}
                        className="w-full p-3 border-2 border-black rounded-xl bg-[#e0e0e0] focus:outline-none focus-visible:outline-4 focus-visible:outline-offset-2 focus-visible:outline-rose-500"
                        required
                    >
                        <option value="">Select a category</option>
                        {PRODUCT_CATEGORIES.map((c) => (
                            <option key={c.value} value={c.value}>
                                {c.label}
                            </option>
                        ))}
                    </select>
                </div>

                <div>
                    <label htmlFor="product-available" className="block text-black font-semibold mb-2">
                        Available
                    </label>
                    <div className="flex items-center space-x-2">
                        <input
                            id="product-available"
                            type="checkbox"
                            name="available"
                            checked={product.available}
                            onChange={handleChange}
                            className="w-5 h-5 border-2 border-black"
                        />
                        <span className="text-black">In Stock</span>
                    </div>
                </div>

                {product.available && (
                    <div>
                        <label htmlFor="product-quantity" className="block text-black font-semibold mb-2">
                            Quantity
                        </label>
                        <input
                            id="product-quantity"
                            type="number"
                            name="quantity"
                            value={product.quantity}
                            onChange={handleChange}
                            min="0"
                            className="w-full p-3 border-2 border-black rounded-xl bg-[#e0e0e0] focus:outline-none focus-visible:outline-4 focus-visible:outline-offset-2 focus-visible:outline-rose-500"
                            required
                        />
                    </div>
                )}

                <div>
                    <label htmlFor="product-image" className="block text-black font-semibold mb-2">
                        Upload Image
                    </label>
                    <input
                        id="product-image"
                        type="file"
                        onChange={handleImageChange}
                        className="block w-full text-sm text-gray-500 file:mr-4 file:py-2 file:px-4 file:rounded-xl file:border-2 file:border-black file:text-sm file:font-semibold file:bg-[#d6d6d6] hover:file:bg-gray-200"
                        accept="image/*"
                        required
                    />
                    {preview && (
                        <div className="mt-4">
                            <img
                                src={preview}
                                alt="Preview"
                                className="w-full h-64 object-cover border-2 border-black rounded-lg"
                            />
                            <p className="mt-2 text-sm text-gray-700">
                                File Size: {fileSize} MB
                            </p>
                        </div>
                    )}
                </div>

                <GalleryUploader
                    images={images}
                    onChange={setImages}
                    onBusyChange={setGalleryBusy}
                    disabled={isSubmitting}
                />

                <button
                    type="submit"
                    disabled={isSubmitting || galleryBusy}
                    className={`w-full py-3 px-6 font-bold rounded-xl shadow-[4px_4px_0px_0px_black] transition
                    ${
                        isSubmitting
                            ? "bg-gray-400 cursor-not-allowed"
                            : "bg-black text-white hover:bg-gray-800"
                    }
                    `}
                >
                    {isSubmitting ? "Adding..." : "Add Product"}
                </button>
            </form>
        </div>
    );
}
