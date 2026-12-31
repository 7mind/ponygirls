import { BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BaboonJsonDecode, BinTools, Lazy } from '../../BaboonSharedRuntime.js';
import { ContentMode_JsonCodec, ContentMode_UEBACodec } from './ContentMode.js';
import { SearchMode_JsonCodec, SearchMode_UEBACodec } from './SearchMode.js';
export class Capabilities {
    _contentMode;
    _searchModes;
    _metadataOnlySearch;
    _chunkBytes;
    _maxListLimit;
    _maxRequestBodyBytes;
    _maxFileBytes;
    _maxArtifactBytes;
    _maxFilesPerArtifact;
    _maxTtlSeconds;
    _cataloguePolicy;
    constructor(contentMode, searchModes, metadataOnlySearch, chunkBytes, maxListLimit, maxRequestBodyBytes, maxFileBytes, maxArtifactBytes, maxFilesPerArtifact, maxTtlSeconds, cataloguePolicy) {
        this._contentMode = contentMode;
        this._searchModes = searchModes;
        this._metadataOnlySearch = metadataOnlySearch;
        this._chunkBytes = chunkBytes;
        this._maxListLimit = maxListLimit;
        this._maxRequestBodyBytes = maxRequestBodyBytes;
        this._maxFileBytes = maxFileBytes;
        this._maxArtifactBytes = maxArtifactBytes;
        this._maxFilesPerArtifact = maxFilesPerArtifact;
        this._maxTtlSeconds = maxTtlSeconds;
        this._cataloguePolicy = cataloguePolicy;
    }
    get contentMode() {
        return this._contentMode;
    }
    get searchModes() {
        return this._searchModes;
    }
    get metadataOnlySearch() {
        return this._metadataOnlySearch;
    }
    get chunkBytes() {
        return this._chunkBytes;
    }
    get maxListLimit() {
        return this._maxListLimit;
    }
    get maxRequestBodyBytes() {
        return this._maxRequestBodyBytes;
    }
    get maxFileBytes() {
        return this._maxFileBytes;
    }
    get maxArtifactBytes() {
        return this._maxArtifactBytes;
    }
    get maxFilesPerArtifact() {
        return this._maxFilesPerArtifact;
    }
    get maxTtlSeconds() {
        return this._maxTtlSeconds;
    }
    get cataloguePolicy() {
        return this._cataloguePolicy;
    }
    toJSON() {
        return {
            contentMode: this._contentMode,
            searchModes: this._searchModes,
            metadataOnlySearch: this._metadataOnlySearch,
            chunkBytes: this._chunkBytes,
            maxListLimit: this._maxListLimit,
            maxRequestBodyBytes: this._maxRequestBodyBytes,
            maxFileBytes: this._maxFileBytes,
            maxArtifactBytes: this._maxArtifactBytes,
            maxFilesPerArtifact: this._maxFilesPerArtifact,
            maxTtlSeconds: this._maxTtlSeconds,
            cataloguePolicy: this._cataloguePolicy
        };
    }
    with(overrides) {
        return new Capabilities('contentMode' in overrides ? overrides.contentMode : this._contentMode, 'searchModes' in overrides ? overrides.searchModes : this._searchModes, 'metadataOnlySearch' in overrides ? overrides.metadataOnlySearch : this._metadataOnlySearch, 'chunkBytes' in overrides ? overrides.chunkBytes : this._chunkBytes, 'maxListLimit' in overrides ? overrides.maxListLimit : this._maxListLimit, 'maxRequestBodyBytes' in overrides ? overrides.maxRequestBodyBytes : this._maxRequestBodyBytes, 'maxFileBytes' in overrides ? overrides.maxFileBytes : this._maxFileBytes, 'maxArtifactBytes' in overrides ? overrides.maxArtifactBytes : this._maxArtifactBytes, 'maxFilesPerArtifact' in overrides ? overrides.maxFilesPerArtifact : this._maxFilesPerArtifact, 'maxTtlSeconds' in overrides ? overrides.maxTtlSeconds : this._maxTtlSeconds, 'cataloguePolicy' in overrides ? overrides.cataloguePolicy : this._cataloguePolicy);
    }
    static fromPlain(obj) {
        return new Capabilities(obj.contentMode, obj.searchModes, obj.metadataOnlySearch, obj.chunkBytes, obj.maxListLimit, obj.maxRequestBodyBytes, obj.maxFileBytes, obj.maxArtifactBytes, obj.maxFilesPerArtifact, obj.maxTtlSeconds, obj.cataloguePolicy);
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return Capabilities.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return Capabilities.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/:#Capabilities';
    baboonTypeIdentifier() {
        return Capabilities.BaboonTypeIdentifier;
    }
    static BaboonSameInVersions = ["1.0.0"];
    baboonSameInVersions() {
        return Capabilities.BaboonSameInVersions;
    }
    static BaboonForwardReadable = { "1.0.0": "identical" };
    baboonForwardReadable() {
        return Capabilities.BaboonForwardReadable;
    }
    static BaboonMinReaderVersions = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" };
    baboonMinReaderVersions() {
        return Capabilities.BaboonMinReaderVersions;
    }
    static jsonCodec() {
        return Capabilities_JsonCodec.instance;
    }
    static binCodec() {
        return Capabilities_UEBACodec.instance;
    }
}
export class Capabilities_JsonCodec {
    encode(ctx, value) {
        if (this !== Capabilities_JsonCodec.lazyInstance.value) {
            return Capabilities_JsonCodec.lazyInstance.value.encode(ctx, value);
        }
        return {
            "contentMode": ContentMode_JsonCodec.instance.encode(BaboonCodecContext.Default, value.contentMode),
            "searchModes": Array.from(value.searchModes).map(item => SearchMode_JsonCodec.instance.encode(BaboonCodecContext.Default, item)),
            "metadataOnlySearch": value.metadataOnlySearch,
            "chunkBytes": value.chunkBytes,
            "maxListLimit": value.maxListLimit,
            "maxRequestBodyBytes": value.maxRequestBodyBytes.toString(),
            "maxFileBytes": value.maxFileBytes.toString(),
            "maxArtifactBytes": value.maxArtifactBytes.toString(),
            "maxFilesPerArtifact": value.maxFilesPerArtifact,
            "maxTtlSeconds": value.maxTtlSeconds,
            "cataloguePolicy": value.cataloguePolicy,
        };
    }
    decode(ctx, json) {
        if (this !== Capabilities_JsonCodec.lazyInstance.value) {
            return Capabilities_JsonCodec.lazyInstance.value.decode(ctx, json);
        }
        const obj = json;
        return new Capabilities(ContentMode_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["contentMode"]), obj["searchModes"].map(item => SearchMode_JsonCodec.instance.decode(BaboonCodecContext.Default, item)), obj["metadataOnlySearch"], BaboonJsonDecode.i32(obj["chunkBytes"]), BaboonJsonDecode.i32(obj["maxListLimit"]), BaboonJsonDecode.i64(obj["maxRequestBodyBytes"]), BaboonJsonDecode.i64(obj["maxFileBytes"]), BaboonJsonDecode.i64(obj["maxArtifactBytes"]), BaboonJsonDecode.i32(obj["maxFilesPerArtifact"]), BaboonJsonDecode.i32(obj["maxTtlSeconds"]), obj["cataloguePolicy"]);
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return Capabilities_JsonCodec.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return Capabilities_JsonCodec.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/:#Capabilities';
    baboonTypeIdentifier() {
        return Capabilities_JsonCodec.BaboonTypeIdentifier;
    }
    static lazyInstance = new Lazy(() => new Capabilities_JsonCodec());
    static get instance() {
        return Capabilities_JsonCodec.lazyInstance.value;
    }
}
export class Capabilities_UEBACodec {
    encode(ctx, value, writer) {
        if (this !== Capabilities_UEBACodec.lazyInstance.value) {
            Capabilities_UEBACodec.lazyInstance.value.encode(ctx, value, writer);
            return;
        }
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                ContentMode_UEBACodec.instance.encode(ctx, value.contentMode, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 1))
                    throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
            }
            {
                const before = buffer.position();
                if (before > 2147483647)
                    throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
                BinTools.writeI32(writer, before);
                BinTools.writeI32(buffer, Array.from(value.searchModes).length);
                for (const item of value.searchModes) {
                    SearchMode_UEBACodec.instance.encode(ctx, item, buffer);
                }
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1))
                    throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647))
                    throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                BinTools.writeBool(buffer, value.metadataOnlySearch);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 1))
                    throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
            }
            {
                const before = buffer.position();
                BinTools.writeI32(buffer, value.chunkBytes);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 4))
                    throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
            }
            {
                const before = buffer.position();
                BinTools.writeI32(buffer, value.maxListLimit);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 4))
                    throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
            }
            {
                const before = buffer.position();
                BinTools.writeI64(buffer, value.maxRequestBodyBytes);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 8))
                    throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
            }
            {
                const before = buffer.position();
                BinTools.writeI64(buffer, value.maxFileBytes);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 8))
                    throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
            }
            {
                const before = buffer.position();
                BinTools.writeI64(buffer, value.maxArtifactBytes);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 8))
                    throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
            }
            {
                const before = buffer.position();
                BinTools.writeI32(buffer, value.maxFilesPerArtifact);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 4))
                    throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
            }
            {
                const before = buffer.position();
                BinTools.writeI32(buffer, value.maxTtlSeconds);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 4))
                    throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
            }
            {
                const before = buffer.position();
                if (before > 2147483647)
                    throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
                BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.cataloguePolicy);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1))
                    throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647))
                    throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        }
        else {
            BinTools.writeByte(writer, 0x00);
            ContentMode_UEBACodec.instance.encode(ctx, value.contentMode, writer);
            BinTools.writeI32(writer, Array.from(value.searchModes).length);
            for (const item of value.searchModes) {
                SearchMode_UEBACodec.instance.encode(ctx, item, writer);
            }
            BinTools.writeBool(writer, value.metadataOnlySearch);
            BinTools.writeI32(writer, value.chunkBytes);
            BinTools.writeI32(writer, value.maxListLimit);
            BinTools.writeI64(writer, value.maxRequestBodyBytes);
            BinTools.writeI64(writer, value.maxFileBytes);
            BinTools.writeI64(writer, value.maxArtifactBytes);
            BinTools.writeI32(writer, value.maxFilesPerArtifact);
            BinTools.writeI32(writer, value.maxTtlSeconds);
            BinTools.writeString(writer, value.cataloguePolicy);
        }
    }
    decode(ctx, reader) {
        if (this !== Capabilities_UEBACodec.lazyInstance.value) {
            return Capabilities_UEBACodec.lazyInstance.value.decode(ctx, reader);
        }
        const indexCount = BinTools.consumeIndex(reader, 2);
        if (ctx.useIndices && indexCount !== 2)
            throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const contentMode = ContentMode_UEBACodec.instance.decode(ctx, reader);
        const searchModes = Array.from({ length: BinTools.readCount(reader) }, () => SearchMode_UEBACodec.instance.decode(ctx, reader));
        const metadataOnlySearch = BinTools.readBool(reader);
        const chunkBytes = BinTools.readI32(reader);
        const maxListLimit = BinTools.readI32(reader);
        const maxRequestBodyBytes = BinTools.readI64(reader);
        const maxFileBytes = BinTools.readI64(reader);
        const maxArtifactBytes = BinTools.readI64(reader);
        const maxFilesPerArtifact = BinTools.readI32(reader);
        const maxTtlSeconds = BinTools.readI32(reader);
        const cataloguePolicy = BinTools.readString(reader);
        return new Capabilities(contentMode, searchModes, metadataOnlySearch, chunkBytes, maxListLimit, maxRequestBodyBytes, maxFileBytes, maxArtifactBytes, maxFilesPerArtifact, maxTtlSeconds, cataloguePolicy);
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return Capabilities_UEBACodec.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return Capabilities_UEBACodec.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/:#Capabilities';
    baboonTypeIdentifier() {
        return Capabilities_UEBACodec.BaboonTypeIdentifier;
    }
    static lazyInstance = new Lazy(() => new Capabilities_UEBACodec());
    static get instance() {
        return Capabilities_UEBACodec.lazyInstance.value;
    }
}
