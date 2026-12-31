import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BaboonJsonDecode, BinTools, Lazy} from '../../BaboonSharedRuntime.js'
import {ContentView, ContentView_JsonCodec, ContentView_UEBACodec} from './ContentView.js'

export class MessageLocation implements BaboonGeneratedLatest {
    private readonly _view: ContentView;
    private readonly _position: number;
    private readonly _total: number;

    constructor(view: ContentView, position: number, total: number) {
        this._view = view
        this._position = position
        this._total = total
    }

    public get view(): ContentView {
        return this._view;
    }
    public get position(): number {
        return this._position;
    }
    public get total(): number {
        return this._total;
    }

    public toJSON(): Record<string, unknown> {
        return {
            view: this._view,
            position: this._position,
            total: this._total
        };
    }

    public with(overrides: {view?: ContentView; position?: number; total?: number}): MessageLocation {
        return new MessageLocation(
            'view' in overrides ? overrides.view! : this._view,
            'position' in overrides ? overrides.position! : this._position,
            'total' in overrides ? overrides.total! : this._total
        );
    }

    public static fromPlain(obj: {view: ContentView; position: number; total: number}): MessageLocation {
        return new MessageLocation(
            obj.view,
            obj.position,
            obj.total
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return MessageLocation.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return MessageLocation.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#MessageLocation'
    public baboonTypeIdentifier() {
        return MessageLocation.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return MessageLocation.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return MessageLocation.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return MessageLocation.BaboonMinReaderVersions
    }
    public static jsonCodec(): MessageLocation_JsonCodec {
        return MessageLocation_JsonCodec.instance
    }
    public static binCodec(): MessageLocation_UEBACodec {
        return MessageLocation_UEBACodec.instance
    }
}

export class MessageLocation_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: MessageLocation): unknown {
        if (this !== MessageLocation_JsonCodec.lazyInstance.value) {
          return MessageLocation_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "view": ContentView_JsonCodec.instance.encode(BaboonCodecContext.Default, value.view),
            "position": value.position,
            "total": value.total,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): MessageLocation {
        if (this !== MessageLocation_JsonCodec .lazyInstance.value) {
            return MessageLocation_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new MessageLocation (
            ContentView_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["view"]),
            BaboonJsonDecode.i32(obj["position"]),
            BaboonJsonDecode.i32(obj["total"]),
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return MessageLocation_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return MessageLocation_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#MessageLocation'
    public baboonTypeIdentifier() {
        return MessageLocation_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new MessageLocation_JsonCodec())
    public static get instance(): MessageLocation_JsonCodec {
        return MessageLocation_JsonCodec.lazyInstance.value
    }
}

export class MessageLocation_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: MessageLocation, writer: BaboonBinWriter): void {
        if (this !== MessageLocation_UEBACodec.lazyInstance.value) {
            MessageLocation_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                ContentView_UEBACodec.instance.encode(ctx, value.view, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                
                BinTools.writeI32(buffer, value.position);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 4)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                
                BinTools.writeI32(buffer, value.total);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 4)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            ContentView_UEBACodec.instance.encode(ctx, value.view, writer);
            BinTools.writeI32(writer, value.position);
            BinTools.writeI32(writer, value.total);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): MessageLocation {
        if (this !== MessageLocation_UEBACodec .lazyInstance.value) {
            return MessageLocation_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const view = ContentView_UEBACodec.instance.decode(ctx, reader);
        const position = BinTools.readI32(reader);
        const total = BinTools.readI32(reader);
        return new MessageLocation(
            view,
            position,
            total,
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return MessageLocation_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return MessageLocation_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#MessageLocation'
    public baboonTypeIdentifier() {
        return MessageLocation_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new MessageLocation_UEBACodec())
    public static get instance(): MessageLocation_UEBACodec {
        return MessageLocation_UEBACodec.lazyInstance.value
    }
}