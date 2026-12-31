import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BinTools, Lazy} from '../../BaboonSharedRuntime.js'
import {Participant, Participant_JsonCodec, Participant_UEBACodec} from './Participant.js'
import {RoomInfo, RoomInfo_JsonCodec, RoomInfo_UEBACodec} from './RoomInfo.js'

export class RosterResult implements BaboonGeneratedLatest {
    private readonly _room: RoomInfo;
    private readonly _participants: Array<Participant>;

    constructor(room: RoomInfo, participants: Array<Participant>) {
        this._room = room
        this._participants = participants
    }

    public get room(): RoomInfo {
        return this._room;
    }
    public get participants(): Array<Participant> {
        return this._participants;
    }

    public toJSON(): Record<string, unknown> {
        return {
            room: this._room,
            participants: this._participants
        };
    }

    public with(overrides: {room?: RoomInfo; participants?: Array<Participant>}): RosterResult {
        return new RosterResult(
            'room' in overrides ? overrides.room! : this._room,
            'participants' in overrides ? overrides.participants! : this._participants
        );
    }

    public static fromPlain(obj: {room: RoomInfo; participants: Array<Participant>}): RosterResult {
        return new RosterResult(
            obj.room,
            obj.participants
        );
    }

    public static readonly BaboonDomainVersion = '0.2.0'
    public baboonDomainVersion() {
        return RosterResult.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'blabber.api'
    public baboonDomainIdentifier() {
        return RosterResult.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'blabber.api/:#RosterResult'
    public baboonTypeIdentifier() {
        return RosterResult.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.2.0"]
    public baboonSameInVersions() {
        return RosterResult.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.2.0": "identical" }
    public baboonForwardReadable() {
        return RosterResult.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.2.0", "prefix-compact": "0.2.0", "prefix-any-mode": "0.2.0", "identical": "0.2.0" }
    public baboonMinReaderVersions() {
        return RosterResult.BaboonMinReaderVersions
    }
    public static jsonCodec(): RosterResult_JsonCodec {
        return RosterResult_JsonCodec.instance
    }
    public static binCodec(): RosterResult_UEBACodec {
        return RosterResult_UEBACodec.instance
    }
}

export class RosterResult_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: RosterResult): unknown {
        if (this !== RosterResult_JsonCodec.lazyInstance.value) {
          return RosterResult_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "room": RoomInfo_JsonCodec.instance.encode(BaboonCodecContext.Default, value.room),
            "participants": Array.from(value.participants).map(item => Participant_JsonCodec.instance.encode(BaboonCodecContext.Default, item)),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): RosterResult {
        if (this !== RosterResult_JsonCodec .lazyInstance.value) {
            return RosterResult_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new RosterResult (
            RoomInfo_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["room"]),
            (obj["participants"] as unknown[]).map(item => Participant_JsonCodec.instance.decode(BaboonCodecContext.Default, item)),
        )
    }

    public static readonly BaboonDomainVersion = '0.2.0'
    public baboonDomainVersion() {
        return RosterResult_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'blabber.api'
    public baboonDomainIdentifier() {
        return RosterResult_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'blabber.api/:#RosterResult'
    public baboonTypeIdentifier() {
        return RosterResult_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new RosterResult_JsonCodec())
    public static get instance(): RosterResult_JsonCodec {
        return RosterResult_JsonCodec.lazyInstance.value
    }
}

export class RosterResult_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: RosterResult, writer: BaboonBinWriter): void {
        if (this !== RosterResult_UEBACodec.lazyInstance.value) {
            RosterResult_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                RoomInfo_UEBACodec.instance.encode(ctx, value.room, buffer);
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
                BinTools.writeI32(buffer, Array.from(value.participants).length);
            for (const item of value.participants) {
                Participant_UEBACodec.instance.encode(ctx, item, buffer);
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
            RoomInfo_UEBACodec.instance.encode(ctx, value.room, writer);
            BinTools.writeI32(writer, Array.from(value.participants).length);
            for (const item of value.participants) {
                Participant_UEBACodec.instance.encode(ctx, item, writer);
            }
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): RosterResult {
        if (this !== RosterResult_UEBACodec .lazyInstance.value) {
            return RosterResult_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 2);
        if (ctx.useIndices && indexCount !== 2) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const room = RoomInfo_UEBACodec.instance.decode(ctx, reader);
        const participants = Array.from({ length: BinTools.readCount(reader) }, () => Participant_UEBACodec.instance.decode(ctx, reader));
        return new RosterResult(
            room,
            participants,
        );
    }

    public static readonly BaboonDomainVersion = '0.2.0'
    public baboonDomainVersion() {
        return RosterResult_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'blabber.api'
    public baboonDomainIdentifier() {
        return RosterResult_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'blabber.api/:#RosterResult'
    public baboonTypeIdentifier() {
        return RosterResult_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new RosterResult_UEBACodec())
    public static get instance(): RosterResult_UEBACodec {
        return RosterResult_UEBACodec.lazyInstance.value
    }
}