import { BaboonDecoderFailure, BinTools, Lazy } from '../../BaboonSharedRuntime.js';
export var SearchCountScope;
(function (SearchCountScope) {
    SearchCountScope["ExactMatches"] = "ExactMatches";
    SearchCountScope["CandidateWindow"] = "CandidateWindow";
})(SearchCountScope || (SearchCountScope = {}));
export const SearchCountScope_values = [
    SearchCountScope.ExactMatches,
    SearchCountScope.CandidateWindow
];
export function SearchCountScope_parse(s) {
    const found = SearchCountScope_values.find(v => v === s);
    if (found === undefined) {
        throw new BaboonDecoderFailure("Unknown SearchCountScope variant: " + s);
    }
    return found;
}
export class SearchCountScope_JsonCodec {
    encode(ctx, value) {
        if (this !== SearchCountScope_JsonCodec.lazyInstance.value) {
            return SearchCountScope_JsonCodec.lazyInstance.value.encode(ctx, value);
        }
        return value;
    }
    decode(ctx, json) {
        if (this !== SearchCountScope_JsonCodec.lazyInstance.value) {
            return SearchCountScope_JsonCodec.lazyInstance.value.decode(ctx, json);
        }
        return SearchCountScope_parse(json);
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return SearchCountScope_JsonCodec.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return SearchCountScope_JsonCodec.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/:#SearchCountScope';
    baboonTypeIdentifier() {
        return SearchCountScope_JsonCodec.BaboonTypeIdentifier;
    }
    static lazyInstance = new Lazy(() => new SearchCountScope_JsonCodec());
    static get instance() {
        return SearchCountScope_JsonCodec.lazyInstance.value;
    }
}
export class SearchCountScope_UEBACodec {
    encode(ctx, value, writer) {
        if (this !== SearchCountScope_UEBACodec.lazyInstance.value) {
            SearchCountScope_UEBACodec.lazyInstance.value.encode(ctx, value, writer);
            return;
        }
        switch (value) {
            case "ExactMatches":
                BinTools.writeByte(writer, 0);
                break;
            case "CandidateWindow":
                BinTools.writeByte(writer, 1);
                break;
            default: throw new Error("Unknown enum variant: " + value);
        }
    }
    decode(ctx, reader) {
        if (this !== SearchCountScope_UEBACodec.lazyInstance.value) {
            return SearchCountScope_UEBACodec.lazyInstance.value.decode(ctx, reader);
        }
        const tag = BinTools.readByte(reader);
        switch (tag) {
            case 0: return "ExactMatches";
            case 1: return "CandidateWindow";
            default: throw new Error("Unknown enum variant tag: " + tag);
        }
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return SearchCountScope_UEBACodec.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return SearchCountScope_UEBACodec.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/:#SearchCountScope';
    baboonTypeIdentifier() {
        return SearchCountScope_UEBACodec.BaboonTypeIdentifier;
    }
    static lazyInstance = new Lazy(() => new SearchCountScope_UEBACodec());
    static get instance() {
        return SearchCountScope_UEBACodec.lazyInstance.value;
    }
}
