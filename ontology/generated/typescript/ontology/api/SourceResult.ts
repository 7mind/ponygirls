import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BaboonJsonDecode, BinTools, Lazy} from '../../BaboonSharedRuntime.js'
import {CapturedEvent, CapturedEvent_JsonCodec, CapturedEvent_UEBACodec} from './CapturedEvent.js'

export class SourceResult implements BaboonGeneratedLatest {
    private readonly _scope: string;
    private readonly _events: Array<CapturedEvent>;
    private readonly _frontier: bigint;
    private readonly _nextAfter: bigint | undefined;

    constructor(scope: string, events: Array<CapturedEvent>, frontier: bigint, nextAfter: bigint | undefined) {
        this._scope = scope
        this._events = events
        this._frontier = frontier
        this._nextAfter = nextAfter
    }

    public get scope(): string {
        return this._scope;
    }
    public get events(): Array<CapturedEvent> {
        return this._events;
    }
    public get frontier(): bigint {
        return this._frontier;
    }
    public get nextAfter(): bigint | undefined {
        return this._nextAfter;
    }

    public toJSON(): Record<string, unknown> {
        return {
            scope: this._scope,
            events: this._events,
            frontier: this._frontier,
            nextAfter: this._nextAfter !== undefined ? this._nextAfter : undefined
        };
    }

    public with(overrides: {scope?: string; events?: Array<CapturedEvent>; frontier?: bigint; nextAfter?: bigint | undefined}): SourceResult {
        return new SourceResult(
            'scope' in overrides ? overrides.scope! : this._scope,
            'events' in overrides ? overrides.events! : this._events,
            'frontier' in overrides ? overrides.frontier! : this._frontier,
            'nextAfter' in overrides ? overrides.nextAfter! : this._nextAfter
        );
    }

    public static fromPlain(obj: {scope: string; events: Array<CapturedEvent>; frontier: bigint; nextAfter: bigint | undefined}): SourceResult {
        return new SourceResult(
            obj.scope,
            obj.events,
            obj.frontier,
            obj.nextAfter
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return SourceResult.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return SourceResult.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#SourceResult'
    public baboonTypeIdentifier() {
        return SourceResult.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.1.0"]
    public baboonSameInVersions() {
        return SourceResult.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.1.0": "identical" }
    public baboonForwardReadable() {
        return SourceResult.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.1.0", "prefix-compact": "0.1.0", "prefix-any-mode": "0.1.0", "identical": "0.1.0" }
    public baboonMinReaderVersions() {
        return SourceResult.BaboonMinReaderVersions
    }
    public static jsonCodec(): SourceResult_JsonCodec {
        return SourceResult_JsonCodec.instance
    }
    public static binCodec(): SourceResult_UEBACodec {
        return SourceResult_UEBACodec.instance
    }
}

export class SourceResult_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: SourceResult): unknown {
        if (this !== SourceResult_JsonCodec.lazyInstance.value) {
          return SourceResult_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "scope": value.scope,
            "events": Array.from(value.events).map(item => CapturedEvent_JsonCodec.instance.encode(BaboonCodecContext.Default, item)),
            "frontier": value.frontier.toString(),
            "nextAfter": value.nextAfter === undefined ? null : value.nextAfter.toString(),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): SourceResult {
        if (this !== SourceResult_JsonCodec .lazyInstance.value) {
            return SourceResult_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new SourceResult (
            obj["scope"] as string,
            (obj["events"] as unknown[]).map(item => CapturedEvent_JsonCodec.instance.decode(BaboonCodecContext.Default, item)),
            BaboonJsonDecode.i64(obj["frontier"]),
            obj["nextAfter"] === undefined || obj["nextAfter"] === null ? undefined : obj["nextAfter"] === undefined || obj["nextAfter"] === null ? undefined : BaboonJsonDecode.i64(obj["nextAfter"]),
        )
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return SourceResult_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return SourceResult_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#SourceResult'
    public baboonTypeIdentifier() {
        return SourceResult_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new SourceResult_JsonCodec())
    public static get instance(): SourceResult_JsonCodec {
        return SourceResult_JsonCodec.lazyInstance.value
    }
}

export class SourceResult_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: SourceResult, writer: BaboonBinWriter): void {
        if (this !== SourceResult_UEBACodec.lazyInstance.value) {
            SourceResult_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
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
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeI32(buffer, Array.from(value.events).length);
            for (const item of value.events) {
                CapturedEvent_UEBACodec.instance.encode(ctx, item, buffer);
            }
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                
                BinTools.writeI64(buffer, value.frontier);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 8)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                if (value.nextAfter === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                BinTools.writeI64(buffer, value.nextAfter);
            }
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!([9, 1].includes(length))) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeString(writer, value.scope);
            BinTools.writeI32(writer, Array.from(value.events).length);
            for (const item of value.events) {
                CapturedEvent_UEBACodec.instance.encode(ctx, item, writer);
            }
            BinTools.writeI64(writer, value.frontier);
            if (value.nextAfter === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                BinTools.writeI64(writer, value.nextAfter);
            }
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): SourceResult {
        if (this !== SourceResult_UEBACodec .lazyInstance.value) {
            return SourceResult_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 3);
        if (ctx.useIndices && indexCount !== 3) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const scope = BinTools.readString(reader);
        const events = Array.from({ length: BinTools.readCount(reader) }, () => CapturedEvent_UEBACodec.instance.decode(ctx, reader));
        const frontier = BinTools.readI64(reader);
        const nextAfter = (!BinTools.readBool(reader) ? undefined : BinTools.readI64(reader));
        return new SourceResult(
            scope,
            events,
            frontier,
            nextAfter,
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return SourceResult_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return SourceResult_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#SourceResult'
    public baboonTypeIdentifier() {
        return SourceResult_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new SourceResult_UEBACodec())
    public static get instance(): SourceResult_UEBACodec {
        return SourceResult_UEBACodec.lazyInstance.value
    }
}