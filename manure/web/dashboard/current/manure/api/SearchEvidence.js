import { BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BinTools, Lazy } from '../../BaboonSharedRuntime.js';
import { EvidenceField_JsonCodec, EvidenceField_UEBACodec } from './EvidenceField.js';
export class SearchEvidence {
    _field;
    _path;
    _text;
    _score;
    constructor(field, path, text, score) {
        this._field = field;
        this._path = path;
        this._text = text;
        this._score = score;
    }
    get field() {
        return this._field;
    }
    get path() {
        return this._path;
    }
    get text() {
        return this._text;
    }
    get score() {
        return this._score;
    }
    toJSON() {
        return {
            field: this._field,
            path: this._path !== undefined ? this._path : undefined,
            text: this._text,
            score: this._score
        };
    }
    with(overrides) {
        return new SearchEvidence('field' in overrides ? overrides.field : this._field, 'path' in overrides ? overrides.path : this._path, 'text' in overrides ? overrides.text : this._text, 'score' in overrides ? overrides.score : this._score);
    }
    static fromPlain(obj) {
        return new SearchEvidence(obj.field, obj.path, obj.text, obj.score);
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return SearchEvidence.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return SearchEvidence.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/:#SearchEvidence';
    baboonTypeIdentifier() {
        return SearchEvidence.BaboonTypeIdentifier;
    }
    static BaboonSameInVersions = ["1.0.0"];
    baboonSameInVersions() {
        return SearchEvidence.BaboonSameInVersions;
    }
    static BaboonForwardReadable = { "1.0.0": "identical" };
    baboonForwardReadable() {
        return SearchEvidence.BaboonForwardReadable;
    }
    static BaboonMinReaderVersions = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" };
    baboonMinReaderVersions() {
        return SearchEvidence.BaboonMinReaderVersions;
    }
    static jsonCodec() {
        return SearchEvidence_JsonCodec.instance;
    }
    static binCodec() {
        return SearchEvidence_UEBACodec.instance;
    }
}
export class SearchEvidence_JsonCodec {
    encode(ctx, value) {
        if (this !== SearchEvidence_JsonCodec.lazyInstance.value) {
            return SearchEvidence_JsonCodec.lazyInstance.value.encode(ctx, value);
        }
        return {
            "field": EvidenceField_JsonCodec.instance.encode(BaboonCodecContext.Default, value.field),
            "path": value.path === undefined ? null : value.path,
            "text": value.text,
            "score": value.score,
        };
    }
    decode(ctx, json) {
        if (this !== SearchEvidence_JsonCodec.lazyInstance.value) {
            return SearchEvidence_JsonCodec.lazyInstance.value.decode(ctx, json);
        }
        const obj = json;
        return new SearchEvidence(EvidenceField_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["field"]), obj["path"] === undefined || obj["path"] === null ? undefined : obj["path"] === undefined || obj["path"] === null ? undefined : obj["path"], obj["text"], obj["score"]);
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return SearchEvidence_JsonCodec.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return SearchEvidence_JsonCodec.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/:#SearchEvidence';
    baboonTypeIdentifier() {
        return SearchEvidence_JsonCodec.BaboonTypeIdentifier;
    }
    static lazyInstance = new Lazy(() => new SearchEvidence_JsonCodec());
    static get instance() {
        return SearchEvidence_JsonCodec.lazyInstance.value;
    }
}
export class SearchEvidence_UEBACodec {
    encode(ctx, value, writer) {
        if (this !== SearchEvidence_UEBACodec.lazyInstance.value) {
            SearchEvidence_UEBACodec.lazyInstance.value.encode(ctx, value, writer);
            return;
        }
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                EvidenceField_UEBACodec.instance.encode(ctx, value.field, buffer);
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
                if (value.path === undefined) {
                    BinTools.writeByte(buffer, 0);
                }
                else {
                    BinTools.writeByte(buffer, 1);
                    BinTools.writeString(buffer, value.path);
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
                if (before > 2147483647)
                    throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
                BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.text);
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
                BinTools.writeF64(buffer, value.score);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 8))
                    throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
            }
            writer.writeAll(buffer.toBytes());
        }
        else {
            BinTools.writeByte(writer, 0x00);
            EvidenceField_UEBACodec.instance.encode(ctx, value.field, writer);
            if (value.path === undefined) {
                BinTools.writeByte(writer, 0);
            }
            else {
                BinTools.writeByte(writer, 1);
                BinTools.writeString(writer, value.path);
            }
            BinTools.writeString(writer, value.text);
            BinTools.writeF64(writer, value.score);
        }
    }
    decode(ctx, reader) {
        if (this !== SearchEvidence_UEBACodec.lazyInstance.value) {
            return SearchEvidence_UEBACodec.lazyInstance.value.decode(ctx, reader);
        }
        const indexCount = BinTools.consumeIndex(reader, 2);
        if (ctx.useIndices && indexCount !== 2)
            throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const field = EvidenceField_UEBACodec.instance.decode(ctx, reader);
        const path = (!BinTools.readBool(reader) ? undefined : BinTools.readString(reader));
        const text = BinTools.readString(reader);
        const score = BinTools.readF64(reader);
        return new SearchEvidence(field, path, text, score);
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return SearchEvidence_UEBACodec.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return SearchEvidence_UEBACodec.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/:#SearchEvidence';
    baboonTypeIdentifier() {
        return SearchEvidence_UEBACodec.BaboonTypeIdentifier;
    }
    static lazyInstance = new Lazy(() => new SearchEvidence_UEBACodec());
    static get instance() {
        return SearchEvidence_UEBACodec.lazyInstance.value;
    }
}
