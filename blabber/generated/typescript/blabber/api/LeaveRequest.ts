import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BinTools, Lazy} from '../../BaboonSharedRuntime.js'

export class LeaveRequest implements BaboonGeneratedLatest {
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

    public with(overrides: {room?: string}): LeaveRequest {
        return new LeaveRequest(
            'room' in overrides ? overrides.room! : this._room
        );
    }

    public static fromPlain(obj: {room: string}): LeaveRequest {
        return new LeaveRequest(
            obj.room
        );
    }

    public static readonly BaboonDomainVersion = '0.2.0'
    public baboonDomainVersion() {
        return LeaveRequest.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'blabber.api'
    public baboonDomainIdentifier() {
        return LeaveRequest.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'blabber.api/:#LeaveRequest'
    public baboonTypeIdentifier() {
        return LeaveRequest.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.2.0"]
    public baboonSameInVersions() {
        return LeaveRequest.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.2.0": "identical" }
    public baboonForwardReadable() {
        return LeaveRequest.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.2.0", "prefix-compact": "0.2.0", "prefix-any-mode": "0.2.0", "identical": "0.2.0" }
    public baboonMinReaderVersions() {
        return LeaveRequest.BaboonMinReaderVersions
    }
    public static jsonCodec(): LeaveRequest_JsonCodec {
        return LeaveRequest_JsonCodec.instance
    }
    public static binCodec(): LeaveRequest_UEBACodec {
        return LeaveRequest_UEBACodec.instance
    }
}

export class LeaveRequest_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: LeaveRequest): unknown {
        if (this !== LeaveRequest_JsonCodec.lazyInstance.value) {
          return LeaveRequest_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "room": value.room,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): LeaveRequest {
        if (this !== LeaveRequest_JsonCodec .lazyInstance.value) {
            return LeaveRequest_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new LeaveRequest (
            obj["room"] as string,
        )
    }

    public static readonly BaboonDomainVersion = '0.2.0'
    public baboonDomainVersion() {
        return LeaveRequest_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'blabber.api'
    public baboonDomainIdentifier() {
        return LeaveRequest_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'blabber.api/:#LeaveRequest'
    public baboonTypeIdentifier() {
        return LeaveRequest_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new LeaveRequest_JsonCodec())
    public static get instance(): LeaveRequest_JsonCodec {
        return LeaveRequest_JsonCodec.lazyInstance.value
    }
}

export class LeaveRequest_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: LeaveRequest, writer: BaboonBinWriter): void {
        if (this !== LeaveRequest_UEBACodec.lazyInstance.value) {
            LeaveRequest_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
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
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): LeaveRequest {
        if (this !== LeaveRequest_UEBACodec .lazyInstance.value) {
            return LeaveRequest_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const room = BinTools.readString(reader);
        return new LeaveRequest(
            room,
        );
    }

    public static readonly BaboonDomainVersion = '0.2.0'
    public baboonDomainVersion() {
        return LeaveRequest_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'blabber.api'
    public baboonDomainIdentifier() {
        return LeaveRequest_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'blabber.api/:#LeaveRequest'
    public baboonTypeIdentifier() {
        return LeaveRequest_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new LeaveRequest_UEBACodec())
    public static get instance(): LeaveRequest_UEBACodec {
        return LeaveRequest_UEBACodec.lazyInstance.value
    }
}