import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BinTools, Lazy} from '../../BaboonSharedRuntime.js'
import {RoomEntry, RoomEntry_JsonCodec, RoomEntry_UEBACodec} from './RoomEntry.js'

export class RoomsResult implements BaboonGeneratedLatest {
    private readonly _rooms: Array<RoomEntry>;

    constructor(rooms: Array<RoomEntry>) {
        this._rooms = rooms
    }

    public get rooms(): Array<RoomEntry> {
        return this._rooms;
    }

    public toJSON(): Record<string, unknown> {
        return {
            rooms: this._rooms
        };
    }

    public with(overrides: {rooms?: Array<RoomEntry>}): RoomsResult {
        return new RoomsResult(
            'rooms' in overrides ? overrides.rooms! : this._rooms
        );
    }

    public static fromPlain(obj: {rooms: Array<RoomEntry>}): RoomsResult {
        return new RoomsResult(
            obj.rooms
        );
    }

    public static readonly BaboonDomainVersion = '0.2.0'
    public baboonDomainVersion() {
        return RoomsResult.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'blabber.api'
    public baboonDomainIdentifier() {
        return RoomsResult.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'blabber.api/:#RoomsResult'
    public baboonTypeIdentifier() {
        return RoomsResult.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.2.0"]
    public baboonSameInVersions() {
        return RoomsResult.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.2.0": "identical" }
    public baboonForwardReadable() {
        return RoomsResult.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.2.0", "prefix-compact": "0.2.0", "prefix-any-mode": "0.2.0", "identical": "0.2.0" }
    public baboonMinReaderVersions() {
        return RoomsResult.BaboonMinReaderVersions
    }
    public static jsonCodec(): RoomsResult_JsonCodec {
        return RoomsResult_JsonCodec.instance
    }
    public static binCodec(): RoomsResult_UEBACodec {
        return RoomsResult_UEBACodec.instance
    }
}

export class RoomsResult_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: RoomsResult): unknown {
        if (this !== RoomsResult_JsonCodec.lazyInstance.value) {
          return RoomsResult_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "rooms": Array.from(value.rooms).map(item => RoomEntry_JsonCodec.instance.encode(BaboonCodecContext.Default, item)),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): RoomsResult {
        if (this !== RoomsResult_JsonCodec .lazyInstance.value) {
            return RoomsResult_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new RoomsResult (
            (obj["rooms"] as unknown[]).map(item => RoomEntry_JsonCodec.instance.decode(BaboonCodecContext.Default, item)),
        )
    }

    public static readonly BaboonDomainVersion = '0.2.0'
    public baboonDomainVersion() {
        return RoomsResult_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'blabber.api'
    public baboonDomainIdentifier() {
        return RoomsResult_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'blabber.api/:#RoomsResult'
    public baboonTypeIdentifier() {
        return RoomsResult_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new RoomsResult_JsonCodec())
    public static get instance(): RoomsResult_JsonCodec {
        return RoomsResult_JsonCodec.lazyInstance.value
    }
}

export class RoomsResult_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: RoomsResult, writer: BaboonBinWriter): void {
        if (this !== RoomsResult_UEBACodec.lazyInstance.value) {
            RoomsResult_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeI32(buffer, Array.from(value.rooms).length);
            for (const item of value.rooms) {
                RoomEntry_UEBACodec.instance.encode(ctx, item, buffer);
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
            BinTools.writeI32(writer, Array.from(value.rooms).length);
            for (const item of value.rooms) {
                RoomEntry_UEBACodec.instance.encode(ctx, item, writer);
            }
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): RoomsResult {
        if (this !== RoomsResult_UEBACodec .lazyInstance.value) {
            return RoomsResult_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const rooms = Array.from({ length: BinTools.readCount(reader) }, () => RoomEntry_UEBACodec.instance.decode(ctx, reader));
        return new RoomsResult(
            rooms,
        );
    }

    public static readonly BaboonDomainVersion = '0.2.0'
    public baboonDomainVersion() {
        return RoomsResult_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'blabber.api'
    public baboonDomainIdentifier() {
        return RoomsResult_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'blabber.api/:#RoomsResult'
    public baboonTypeIdentifier() {
        return RoomsResult_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new RoomsResult_UEBACodec())
    public static get instance(): RoomsResult_UEBACodec {
        return RoomsResult_UEBACodec.lazyInstance.value
    }
}