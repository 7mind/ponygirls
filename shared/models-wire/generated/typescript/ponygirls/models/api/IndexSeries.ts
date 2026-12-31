import {type BaboonGeneratedLatest} from '../../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BaboonJsonDecode, BinTools, Lazy} from '../../../BaboonSharedRuntime.js'

export class IndexSeries implements BaboonGeneratedLatest {
    private readonly _sources: Array<bigint | undefined>;
    private readonly _embedded: Array<bigint | undefined>;
    private readonly _pending: Array<bigint | undefined>;
    private readonly _pendingMax: Array<bigint | undefined>;
    private readonly _failed: Array<bigint | undefined>;

    constructor(sources: Array<bigint | undefined>, embedded: Array<bigint | undefined>, pending: Array<bigint | undefined>, pendingMax: Array<bigint | undefined>, failed: Array<bigint | undefined>) {
        this._sources = sources
        this._embedded = embedded
        this._pending = pending
        this._pendingMax = pendingMax
        this._failed = failed
    }

    public get sources(): Array<bigint | undefined> {
        return this._sources;
    }
    public get embedded(): Array<bigint | undefined> {
        return this._embedded;
    }
    public get pending(): Array<bigint | undefined> {
        return this._pending;
    }
    public get pendingMax(): Array<bigint | undefined> {
        return this._pendingMax;
    }
    public get failed(): Array<bigint | undefined> {
        return this._failed;
    }

    public toJSON(): Record<string, unknown> {
        return {
            sources: this._sources,
            embedded: this._embedded,
            pending: this._pending,
            pendingMax: this._pendingMax,
            failed: this._failed
        };
    }

    public with(overrides: {sources?: Array<bigint | undefined>; embedded?: Array<bigint | undefined>; pending?: Array<bigint | undefined>; pendingMax?: Array<bigint | undefined>; failed?: Array<bigint | undefined>}): IndexSeries {
        return new IndexSeries(
            'sources' in overrides ? overrides.sources! : this._sources,
            'embedded' in overrides ? overrides.embedded! : this._embedded,
            'pending' in overrides ? overrides.pending! : this._pending,
            'pendingMax' in overrides ? overrides.pendingMax! : this._pendingMax,
            'failed' in overrides ? overrides.failed! : this._failed
        );
    }

    public static fromPlain(obj: {sources: Array<bigint | undefined>; embedded: Array<bigint | undefined>; pending: Array<bigint | undefined>; pendingMax: Array<bigint | undefined>; failed: Array<bigint | undefined>}): IndexSeries {
        return new IndexSeries(
            obj.sources,
            obj.embedded,
            obj.pending,
            obj.pendingMax,
            obj.failed
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return IndexSeries.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.models.api'
    public baboonDomainIdentifier() {
        return IndexSeries.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.models.api/:#IndexSeries'
    public baboonTypeIdentifier() {
        return IndexSeries.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.0.0"]
    public baboonSameInVersions() {
        return IndexSeries.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.0.0": "identical" }
    public baboonForwardReadable() {
        return IndexSeries.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" }
    public baboonMinReaderVersions() {
        return IndexSeries.BaboonMinReaderVersions
    }
    public static jsonCodec(): IndexSeries_JsonCodec {
        return IndexSeries_JsonCodec.instance
    }
    public static binCodec(): IndexSeries_UEBACodec {
        return IndexSeries_UEBACodec.instance
    }
}

export class IndexSeries_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: IndexSeries): unknown {
        if (this !== IndexSeries_JsonCodec.lazyInstance.value) {
          return IndexSeries_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "sources": Array.from(value.sources).map(item => item === undefined ? null : item.toString()),
            "embedded": Array.from(value.embedded).map(item => item === undefined ? null : item.toString()),
            "pending": Array.from(value.pending).map(item => item === undefined ? null : item.toString()),
            "pendingMax": Array.from(value.pendingMax).map(item => item === undefined ? null : item.toString()),
            "failed": Array.from(value.failed).map(item => item === undefined ? null : item.toString()),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): IndexSeries {
        if (this !== IndexSeries_JsonCodec .lazyInstance.value) {
            return IndexSeries_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new IndexSeries (
            (obj["sources"] as unknown[]).map(item => item === undefined || item === null ? undefined : BaboonJsonDecode.i64(item)),
            (obj["embedded"] as unknown[]).map(item => item === undefined || item === null ? undefined : BaboonJsonDecode.i64(item)),
            (obj["pending"] as unknown[]).map(item => item === undefined || item === null ? undefined : BaboonJsonDecode.i64(item)),
            (obj["pendingMax"] as unknown[]).map(item => item === undefined || item === null ? undefined : BaboonJsonDecode.i64(item)),
            (obj["failed"] as unknown[]).map(item => item === undefined || item === null ? undefined : BaboonJsonDecode.i64(item)),
        )
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return IndexSeries_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.models.api'
    public baboonDomainIdentifier() {
        return IndexSeries_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.models.api/:#IndexSeries'
    public baboonTypeIdentifier() {
        return IndexSeries_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new IndexSeries_JsonCodec())
    public static get instance(): IndexSeries_JsonCodec {
        return IndexSeries_JsonCodec.lazyInstance.value
    }
}

export class IndexSeries_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: IndexSeries, writer: BaboonBinWriter): void {
        if (this !== IndexSeries_UEBACodec.lazyInstance.value) {
            IndexSeries_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeI32(buffer, Array.from(value.sources).length);
            for (const item of value.sources) {
                if (item === undefined) {
                    BinTools.writeByte(buffer, 0);
                } else {
                    BinTools.writeByte(buffer, 1);
                    BinTools.writeI64(buffer, item);
                }
            }
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeI32(buffer, Array.from(value.embedded).length);
            for (const item of value.embedded) {
                if (item === undefined) {
                    BinTools.writeByte(buffer, 0);
                } else {
                    BinTools.writeByte(buffer, 1);
                    BinTools.writeI64(buffer, item);
                }
            }
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeI32(buffer, Array.from(value.pending).length);
            for (const item of value.pending) {
                if (item === undefined) {
                    BinTools.writeByte(buffer, 0);
                } else {
                    BinTools.writeByte(buffer, 1);
                    BinTools.writeI64(buffer, item);
                }
            }
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeI32(buffer, Array.from(value.pendingMax).length);
            for (const item of value.pendingMax) {
                if (item === undefined) {
                    BinTools.writeByte(buffer, 0);
                } else {
                    BinTools.writeByte(buffer, 1);
                    BinTools.writeI64(buffer, item);
                }
            }
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeI32(buffer, Array.from(value.failed).length);
            for (const item of value.failed) {
                if (item === undefined) {
                    BinTools.writeByte(buffer, 0);
                } else {
                    BinTools.writeByte(buffer, 1);
                    BinTools.writeI64(buffer, item);
                }
            }
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeI32(writer, Array.from(value.sources).length);
            for (const item of value.sources) {
                if (item === undefined) {
                    BinTools.writeByte(writer, 0);
                } else {
                    BinTools.writeByte(writer, 1);
                    BinTools.writeI64(writer, item);
                }
            }
            BinTools.writeI32(writer, Array.from(value.embedded).length);
            for (const item of value.embedded) {
                if (item === undefined) {
                    BinTools.writeByte(writer, 0);
                } else {
                    BinTools.writeByte(writer, 1);
                    BinTools.writeI64(writer, item);
                }
            }
            BinTools.writeI32(writer, Array.from(value.pending).length);
            for (const item of value.pending) {
                if (item === undefined) {
                    BinTools.writeByte(writer, 0);
                } else {
                    BinTools.writeByte(writer, 1);
                    BinTools.writeI64(writer, item);
                }
            }
            BinTools.writeI32(writer, Array.from(value.pendingMax).length);
            for (const item of value.pendingMax) {
                if (item === undefined) {
                    BinTools.writeByte(writer, 0);
                } else {
                    BinTools.writeByte(writer, 1);
                    BinTools.writeI64(writer, item);
                }
            }
            BinTools.writeI32(writer, Array.from(value.failed).length);
            for (const item of value.failed) {
                if (item === undefined) {
                    BinTools.writeByte(writer, 0);
                } else {
                    BinTools.writeByte(writer, 1);
                    BinTools.writeI64(writer, item);
                }
            }
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): IndexSeries {
        if (this !== IndexSeries_UEBACodec .lazyInstance.value) {
            return IndexSeries_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 5);
        if (ctx.useIndices && indexCount !== 5) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const sources = Array.from({ length: BinTools.readCount(reader) }, () => (!BinTools.readBool(reader) ? undefined : BinTools.readI64(reader)));
        const embedded = Array.from({ length: BinTools.readCount(reader) }, () => (!BinTools.readBool(reader) ? undefined : BinTools.readI64(reader)));
        const pending = Array.from({ length: BinTools.readCount(reader) }, () => (!BinTools.readBool(reader) ? undefined : BinTools.readI64(reader)));
        const pendingMax = Array.from({ length: BinTools.readCount(reader) }, () => (!BinTools.readBool(reader) ? undefined : BinTools.readI64(reader)));
        const failed = Array.from({ length: BinTools.readCount(reader) }, () => (!BinTools.readBool(reader) ? undefined : BinTools.readI64(reader)));
        return new IndexSeries(
            sources,
            embedded,
            pending,
            pendingMax,
            failed,
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return IndexSeries_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.models.api'
    public baboonDomainIdentifier() {
        return IndexSeries_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.models.api/:#IndexSeries'
    public baboonTypeIdentifier() {
        return IndexSeries_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new IndexSeries_UEBACodec())
    public static get instance(): IndexSeries_UEBACodec {
        return IndexSeries_UEBACodec.lazyInstance.value
    }
}