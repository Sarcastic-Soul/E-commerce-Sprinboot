import { useAuth } from "../../context/AuthContext";

/** Tells the demo admin up front that saving will be refused. Nothing for a real admin. */
export default function ReadOnlyNotice() {
    const { user } = useAuth();
    if (!user?.readOnly) return null;

    return (
        <p className="mb-6 max-w-3xl border-l-8 border-yellow-400 pl-4 py-1 font-bold">
            You are using the demo admin. Look at anything you like; changes are switched off so
            the shop stays intact for the next visitor. Other customers' names and addresses are
            hidden.
        </p>
    );
}
