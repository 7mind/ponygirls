import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BaboonJsonDecode, BinTools, Lazy} from '../../BaboonSharedRuntime.js'
import {GraphRecord, GraphRecord_JsonCodec, GraphRecord_UEBACodec} from './GraphRecord.js'

export class ReadResult implements BaboonGeneratedLatest {
    private readonly _scope: string;
    private readonly _generation: bigint;
    private readonly _records: Array<GraphRecord>;
    private readonly _cursor: string | undefined;

    constructor(scope: string, generation: bigint, records: Array<GraphRecord>, cursor: string | undefined) {
        this._scope = scope
        this._generation = generation
        this._records = records
        this._cursor = cursor
    }

    public get scope(): string {
        return this._scope;
    }
    public get generation(): bigint {
        return this._generation;
    }
    public get records(): Array<GraphRecord> {
        return this._records;
    }
    public get cursor(): string | undefined {
        return this._cursor;
    }

    public toJSON(): Record<string, unknown> {
        return {
            scope: this._scope,
            generation: this._generation,
            records: this._records,
            cursor: this._cursor !== undefined ? this._cursor : undefined
        };
    }

    public with(overrides: {scope?: string; generation?: bigint; records?: Array<GraphRecord>; cursor?: string | undefined}): ReadResult {
        return new ReadResult(
            'scope' in overrides ? overrides.scope! : this._scope,
            'generation' in overrides ? overrides.generation! : this._generation,
            'records' in overrides ? overrides.records! : this._records,
            'cursor' in overrides ? overrides.cursor! : this._cursor
        );
    }

    public static fromPlain(obj: {scope: string; generation: bigint; records: Array<GraphRecord>; cursor: string | undefined}): ReadResult {
        return new ReadResult(
            obj.scope,
            obj.generation,
            obj.records,
            obj.cursor
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return ReadResult.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return ReadResult.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#ReadResult'
    public baboonTypeIdentifier() {
        return ReadResult.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.1.0"]
    public baboonSameInVersions() {
        return ReadResult.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.1.0": "identical" }
    public baboonForwardReadable() {
        return ReadResult.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.1.0", "prefix-compact": "0.1.0", "prefix-any-mode": "0.1.0", "identical": "0.1.0" }
    public baboonMinReaderVersions() {
        return ReadResult.BaboonMinReaderVersions
    }
    public static jsonCodec(): ReadResult_JsonCodec {
        return ReadResult_JsonCodec.instance
    }
    public static binCodec(): ReadResult_UEBACodec {
        return ReadResult_UEBACodec.instance
    }
}

export class ReadResult_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: ReadResult): unknown {
        if (this !== ReadResult_JsonCodec.lazyInstance.value) {
          return ReadResult_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "scope": value.scope,
            "generation": value.generation.toString(),
            "records": Array.from(value.records).map(item => GraphRecord_JsonCodec.instance.encode(BaboonCodecContext.Default, item)),
            "cursor": value.cursor === undefined ? null : value.cursor,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): ReadResult {
        if (this !== ReadResult_JsonCodec .lazyInstance.value) {
            return ReadResult_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new ReadResult (
            obj["scope"] as string,
            BaboonJsonDecode.i64(obj["generation"]),
            (obj["records"] as unknown[]).map(item => GraphRecord_JsonCodec.instance.decode(BaboonCodecContext.Default, item)),
            obj["cursor"] === undefined || obj["cursor"] === null ? undefined : obj["cursor"] === undefined || obj["cursor"] === null ? undefined : obj["cursor"] as string,
        )
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return ReadResult_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return ReadResult_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#ReadResult'
    public baboonTypeIdentifier() {
        return ReadResult_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ReadResult_JsonCodec())
    public static get instance(): ReadResult_JsonCodec {
        return ReadResult_JsonCodec.lazyInstance.value
    }
}

export class ReadResult_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: ReadResult, writer: BaboonBinWriter): void {
        if (this !== ReadResult_UEBACodec.lazyInstance.value) {
            ReadResult_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.scope);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                
                BinTools.writeI64(buffer, value.generation);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 8)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeI32(buffer, Array.from(value.records).length);
            for (const item of value.records) {
                GraphRecord_UEBACodec.instance.encode(ctx, item, buffer);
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
                if (value.cursor === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                BinTools.writeString(buffer, value.cursor);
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
            BinTools.writeString(writer, value.scope);
            BinTools.writeI64(writer, value.generation);
            BinTools.writeI32(writer, Array.from(value.records).length);
            for (const item of value.records) {
                GraphRecord_UEBACodec.instance.encode(ctx, item, writer);
            }
            if (value.cursor === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                BinTools.writeString(writer, value.cursor);
            }
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): ReadResult {
        if (this !== ReadResult_UEBACodec .lazyInstance.value) {
            return ReadResult_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 3);
        if (ctx.useIndices && indexCount !== 3) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const scope = BinTools.readString(reader);
        const generation = BinTools.readI64(reader);
        const records = Array.from({ length: BinTools.readCount(reader) }, () => GraphRecord_UEBACodec.instance.decode(ctx, reader));
        const cursor = (!BinTools.readBool(reader) ? undefined : BinTools.readString(reader));
        return new ReadResult(
            scope,
            generation,
            records,
            cursor,
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return ReadResult_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return ReadResult_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#ReadResult'
    public baboonTypeIdentifier() {
        return ReadResult_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ReadResult_UEBACodec())
    public static get instance(): ReadResult_UEBACodec {
        return ReadResult_UEBACodec.lazyInstance.value
    }
}