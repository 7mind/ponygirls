import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BaboonJsonDecode, BinTools, Lazy} from '../../BaboonSharedRuntime.js'
import {McpTestItem, McpTestItem_JsonCodec, McpTestItem_UEBACodec} from './McpTestItem.js'

export class McpTestEvent implements BaboonGeneratedLatest {
    private readonly _sequence: bigint;
    private readonly _observedAt: string;
    private readonly _item: McpTestItem;

    constructor(sequence: bigint, observedAt: string, item: McpTestItem) {
        this._sequence = sequence
        this._observedAt = observedAt
        this._item = item
    }

    public get sequence(): bigint {
        return this._sequence;
    }
    public get observedAt(): string {
        return this._observedAt;
    }
    public get item(): McpTestItem {
        return this._item;
    }

    public toJSON(): Record<string, unknown> {
        return {
            sequence: this._sequence,
            observedAt: this._observedAt,
            item: this._item
        };
    }

    public with(overrides: {sequence?: bigint; observedAt?: string; item?: McpTestItem}): McpTestEvent {
        return new McpTestEvent(
            'sequence' in overrides ? overrides.sequence! : this._sequence,
            'observedAt' in overrides ? overrides.observedAt! : this._observedAt,
            'item' in overrides ? overrides.item! : this._item
        );
    }

    public static fromPlain(obj: {sequence: bigint; observedAt: string; item: McpTestItem}): McpTestEvent {
        return new McpTestEvent(
            obj.sequence,
            obj.observedAt,
            obj.item
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return McpTestEvent.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return McpTestEvent.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#McpTestEvent'
    public baboonTypeIdentifier() {
        return McpTestEvent.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return McpTestEvent.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return McpTestEvent.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return McpTestEvent.BaboonMinReaderVersions
    }
    public static jsonCodec(): McpTestEvent_JsonCodec {
        return McpTestEvent_JsonCodec.instance
    }
    public static binCodec(): McpTestEvent_UEBACodec {
        return McpTestEvent_UEBACodec.instance
    }
}

export class McpTestEvent_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: McpTestEvent): unknown {
        if (this !== McpTestEvent_JsonCodec.lazyInstance.value) {
          return McpTestEvent_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "sequence": value.sequence.toString(),
            "observedAt": value.observedAt,
            "item": McpTestItem_JsonCodec.instance.encode(BaboonCodecContext.Default, value.item),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): McpTestEvent {
        if (this !== McpTestEvent_JsonCodec .lazyInstance.value) {
            return McpTestEvent_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new McpTestEvent (
            BaboonJsonDecode.i64(obj["sequence"]),
            obj["observedAt"] as string,
            McpTestItem_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["item"]),
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return McpTestEvent_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return McpTestEvent_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#McpTestEvent'
    public baboonTypeIdentifier() {
        return McpTestEvent_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new McpTestEvent_JsonCodec())
    public static get instance(): McpTestEvent_JsonCodec {
        return McpTestEvent_JsonCodec.lazyInstance.value
    }
}

export class McpTestEvent_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: McpTestEvent, writer: BaboonBinWriter): void {
        if (this !== McpTestEvent_UEBACodec.lazyInstance.value) {
            McpTestEvent_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                
                BinTools.writeI64(buffer, value.sequence);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 8)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.observedAt);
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
                McpTestItem_UEBACodec.instance.encode(ctx, value.item, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 2)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeI64(writer, value.sequence);
            BinTools.writeString(writer, value.observedAt);
            McpTestItem_UEBACodec.instance.encode(ctx, value.item, writer);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): McpTestEvent {
        if (this !== McpTestEvent_UEBACodec .lazyInstance.value) {
            return McpTestEvent_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 2);
        if (ctx.useIndices && indexCount !== 2) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const sequence = BinTools.readI64(reader);
        const observedAt = BinTools.readString(reader);
        const item = McpTestItem_UEBACodec.instance.decode(ctx, reader);
        return new McpTestEvent(
            sequence,
            observedAt,
            item,
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return McpTestEvent_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return McpTestEvent_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#McpTestEvent'
    public baboonTypeIdentifier() {
        return McpTestEvent_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new McpTestEvent_UEBACodec())
    public static get instance(): McpTestEvent_UEBACodec {
        return McpTestEvent_UEBACodec.lazyInstance.value
    }
}