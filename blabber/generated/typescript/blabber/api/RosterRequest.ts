import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BinTools, Lazy} from '../../BaboonSharedRuntime.js'

export class RosterRequest implements BaboonGeneratedLatest {
    private readonly _room: string;

    constructor(room: string) {
        this._room = room
    }

    public get room(): string {
        return this._room;
    }

    public toJSON(): Record<string, unknown> {
        return {
            room: this._room
        };
    }

    public with(overrides: {room?: string}): RosterRequest {
        return new RosterRequest(
            'room' in overrides ? overrides.room! : this._room
        );
    }

    public static fromPlain(obj: {room: string}): RosterRequest {
        return new RosterRequest(
            obj.room
        );
    }

    public static readonly BaboonDomainVersion = '0.2.0'
    public baboonDomainVersion() {
        return RosterRequest.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'blabber.api'
    public baboonDomainIdentifier() {
        return RosterRequest.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'blabber.api/:#RosterRequest'
    public baboonTypeIdentifier() {
        return RosterRequest.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.2.0"]
    public baboonSameInVersions() {
        return RosterRequest.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.2.0": "identical" }
    public baboonForwardReadable() {
        return RosterRequest.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.2.0", "prefix-compact": "0.2.0", "prefix-any-mode": "0.2.0", "identical": "0.2.0" }
    public baboonMinReaderVersions() {
        return RosterRequest.BaboonMinReaderVersions
    }
    public static jsonCodec(): RosterRequest_JsonCodec {
        return RosterRequest_JsonCodec.instance
    }
    public static binCodec(): RosterRequest_UEBACodec {
        return RosterRequest_UEBACodec.instance
    }
}

export class RosterRequest_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: RosterRequest): unknown {
        if (this !== RosterRequest_JsonCodec.lazyInstance.value) {
          return RosterRequest_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "room": value.room,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): RosterRequest {
        if (this !== RosterRequest_JsonCodec .lazyInstance.value) {
            return RosterRequest_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new RosterRequest (
            obj["room"] as string,
        )
    }

    public static readonly BaboonDomainVersion = '0.2.0'
    public baboonDomainVersion() {
        return RosterRequest_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'blabber.api'
    public baboonDomainIdentifier() {
        return RosterRequest_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'blabber.api/:#RosterRequest'
    public baboonTypeIdentifier() {
        return RosterRequest_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new RosterRequest_JsonCodec())
    public static get instance(): RosterRequest_JsonCodec {
        return RosterRequest_JsonCodec.lazyInstance.value
    }
}

export class RosterRequest_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: RosterRequest, writer: BaboonBinWriter): void {
        if (this !== RosterRequest_UEBACodec.lazyInstance.value) {
            RosterRequest_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.room);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeString(writer, value.room);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): RosterRequest {
        if (this !== RosterRequest_UEBACodec .lazyInstance.value) {
            return RosterRequest_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const room = BinTools.readString(reader);
        return new RosterRequest(
            room,
        );
    }

    public static readonly BaboonDomainVersion = '0.2.0'
    public baboonDomainVersion() {
        return RosterRequest_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'blabber.api'
    public baboonDomainIdentifier() {
        return RosterRequest_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'blabber.api/:#RosterRequest'
    public baboonTypeIdentifier() {
        return RosterRequest_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new RosterRequest_UEBACodec())
    public static get instance(): RosterRequest_UEBACodec {
        return RosterRequest_UEBACodec.lazyInstance.value
    }
}